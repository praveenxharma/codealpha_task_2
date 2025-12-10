import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * StockTradingApp.java
 *
 * Simple console-based stock trading simulation:
 * - Simulates market with a few stocks and periodic price updates (background thread)
 * - Users can buy/sell using available cash
 * - Portfolio tracks holdings, cash, realized/unrealized P/L
 * - Transactions recorded
 * - Save/Load portfolio & transactions to file (serialization)
 *
 * Compile:
 *   javac StockTradingApp.java
 * Run:
 *   java StockTradingApp
 */

public class StockTradingApp {
    // ------------------------
    // Model classes
    // ------------------------
    static class Stock implements Serializable {
        private static final long serialVersionUID = 1L;
        String symbol;
        String name;
        volatile double price; // current market price

        public Stock(String symbol, String name, double price) {
            this.symbol = symbol;
            this.name = name;
            this.price = price;
        }

        @Override
        public String toString() {
            return String.format("%s (%s) : ₹%.2f", symbol, name, price);
        }
    }

    static class Transaction implements Serializable {
        private static final long serialVersionUID = 1L;
        final Date timestamp;
        final String type; // BUY or SELL
        final String symbol;
        final int qty;
        final double pricePerShare;
        final double total;

        public Transaction(String type, String symbol, int qty, double pricePerShare) {
            this.timestamp = new Date();
            this.type = type;
            this.symbol = symbol;
            this.qty = qty;
            this.pricePerShare = pricePerShare;
            this.total = qty * pricePerShare;
        }

        @Override
        public String toString() {
            return String.format("%s | %s %d x %s @ ₹%.2f = ₹%.2f",
                    timestamp.toString(), type, qty, symbol, pricePerShare, total);
        }
    }

    static class Holding implements Serializable {
        private static final long serialVersionUID = 1L;
        String symbol;
        int qty;
        double avgPrice; // average purchase price per share

        public Holding(String symbol, int qty, double avgPrice) {
            this.symbol = symbol;
            this.qty = qty;
            this.avgPrice = avgPrice;
        }

        @Override
        public String toString() {
            return String.format("%s : %d shares @ avg ₹%.2f", symbol, qty, avgPrice);
        }
    }

    static class Portfolio implements Serializable {
        private static final long serialVersionUID = 1L;
        double cash;
        ArrayList<Holding> holdings = new ArrayList<>();
        ArrayList<Transaction> history = new ArrayList<>();

        public Portfolio(double initialCash) {
            this.cash = initialCash;
        }

        // find holding by symbol
        public Holding findHolding(String symbol) {
            for (Holding h : holdings) if (h.symbol.equalsIgnoreCase(symbol)) return h;
            return null;
        }

        // add or update holding after buy
        public void buy(String symbol, int qty, double pricePerShare) {
            if (qty <= 0) throw new IllegalArgumentException("Quantity must be positive");
            double total = qty * pricePerShare;
            cash -= total;
            Holding h = findHolding(symbol);
            if (h == null) {
                holdings.add(new Holding(symbol, qty, pricePerShare));
            } else {
                // update average price
                double existingValue = h.avgPrice * h.qty;
                double newValue = pricePerShare * qty;
                int newQty = h.qty + qty;
                h.avgPrice = (existingValue + newValue) / newQty;
                h.qty = newQty;
            }
            history.add(new Transaction("BUY", symbol, qty, pricePerShare));
        }

        // sell holdings (assumes enough shares)
        public void sell(String symbol, int qty, double pricePerShare) {
            if (qty <= 0) throw new IllegalArgumentException("Quantity must be positive");
            Holding h = findHolding(symbol);
            if (h == null || h.qty < qty) throw new IllegalArgumentException("Not enough shares to sell");
            double total = qty * pricePerShare;
            cash += total;
            h.qty -= qty;
            if (h.qty == 0) holdings.remove(h);
            history.add(new Transaction("SELL", symbol, qty, pricePerShare));
        }

        // unrealized P/L using current prices map
        public double unrealizedPL(Map<String, Stock> market) {
            double pl = 0.0;
            for (Holding h : holdings) {
                Stock s = market.get(h.symbol.toUpperCase());
                if (s != null) {
                    pl += (s.price - h.avgPrice) * h.qty;
                }
            }
            return pl;
        }

        // realized P/L computed from transaction history (simple method)
        public double realizedPL() {
            // approximate: track cash flows: BUY reduces cash, SELL increases cash
            // In this simple model, realized PL = total proceeds from sells - cost basis of sold shares
            // We'll compute by scanning history and maintaining per-symbol sold cost basis (FIFO)
            Map<String, Deque<Integer>> qtyQueue = new HashMap<>();
            Map<String, Deque<Double>> priceQueue = new HashMap<>();
            double realized = 0.0;
            for (Transaction t : history) {
                String sym = t.symbol.toUpperCase();
                if (t.type.equals("BUY")) {
                    qtyQueue.putIfAbsent(sym, new LinkedList<>());
                    priceQueue.putIfAbsent(sym, new LinkedList<>());
                    qtyQueue.get(sym).add(t.qty);
                    priceQueue.get(sym).add(t.pricePerShare);
                } else if (t.type.equals("SELL")) {
                    int remaining = t.qty;
                    // consume from buy queue (FIFO)
                    Deque<Integer> qQ = qtyQueue.getOrDefault(sym, new LinkedList<>());
                    Deque<Double> pQ = priceQueue.getOrDefault(sym, new LinkedList<>());
                    while (remaining > 0 && !qQ.isEmpty()) {
                        int available = qQ.peek();
                        double buyPrice = pQ.peek();
                        if (available <= remaining) {
                            // fully consume
                            realized += (t.pricePerShare - buyPrice) * available;
                            remaining -= available;
                            qQ.poll();
                            pQ.poll();
                        } else {
                            // partially consume
                            realized += (t.pricePerShare - buyPrice) * remaining;
                            qQ.poll();
                            pQ.poll();
                            qQ.addFirst(available - remaining);
                            pQ.addFirst(buyPrice); // same buy price for leftover
                            remaining = 0;
                        }
                    }
                    // if sells without buys, we ignore unmatched (could be short sell) - not handled here
                }
            }
            return realized;
        }
    }

    // ------------------------
    // Market simulator
    // ------------------------
    static class Market {
        final Map<String, Stock> stocks = new ConcurrentHashMap<>();
        final Random rnd = new Random();
        ScheduledExecutorService scheduler;

        public Market() {
            // seed some stocks
            addStock(new Stock("INFY", "Infosys", 1400.0));
            addStock(new Stock("TCS", "Tata Consultancy", 3300.0));
            addStock(new Stock("RELI", "Reliance", 2600.0));
            addStock(new Stock("HDFC", "HDFC Bank", 1500.0));
            addStock(new Stock("ICIC", "ICICI Bank", 950.0));
        }

        public final void addStock(Stock s) {
            stocks.put(s.symbol.toUpperCase(), s);
        }

        public Stock getStock(String symbol) {
            return stocks.get(symbol.toUpperCase());
        }

        public void printMarket() {
            System.out.println("\n--- MARKET DATA ---");
            for (Stock s : stocks.values()) {
                System.out.printf("%-6s %-20s ₹%.2f\n", s.symbol, s.name, s.price);
            }
        }

        // start background price updates
        public void startAutoUpdate() {
            if (scheduler != null && !scheduler.isShutdown()) return;
            
            scheduler = Executors.newSingleThreadScheduledExecutor();
            // Schedule updates every 3 seconds
            scheduler.scheduleAtFixedRate(() -> {
                for (Stock s : stocks.values()) {
                    double changePct = (rnd.nextDouble() - 0.5) * 0.06; // -3% .. +3%
                    s.price = Math.max(1.0, s.price * (1 + changePct));
                }
            }, 2, 3, TimeUnit.SECONDS);
        }

        public void stopAutoUpdate() {
            if (scheduler != null) {
                scheduler.shutdown();
            }
        }
    }

    // ------------------------
    // Persistence (save/load portfolio)
    // ------------------------
    static class Storage {
        private Storage() {} // Prevent instantiation

        public static void savePortfolio(Portfolio p, String filename) throws IOException {
            try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(filename))) {
                oos.writeObject(p);
            }
        }

        public static Portfolio loadPortfolio(String filename) throws IOException, ClassNotFoundException {
            try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(filename))) {
                return (Portfolio) ois.readObject();
            }
        }
    }

    // ------------------------
    // Utility & Main
    // ------------------------

    private static String readLine(Scanner sc, String prompt) {
        System.out.print(prompt);
        return sc.nextLine().trim();
    }

    private static int readInt(Scanner sc, String prompt) {
        while (true) {
            try {
                System.out.print(prompt);
                String s = sc.nextLine().trim();
                return Integer.parseInt(s);
            } catch (NumberFormatException e) {
                System.out.println("Invalid number. Try again.");
            }
        }
    }

    private static double readDouble(Scanner sc, String prompt) {
        while (true) {
            try {
                System.out.print(prompt);
                String s = sc.nextLine().trim();
                return Double.parseDouble(s);
            } catch (NumberFormatException e) {
                System.out.println("Invalid decimal. Try again.");
            }
        }
    }

    public static void main(String[] args) {
        Market market = new Market();
        Portfolio portfolio = new Portfolio(100000.0); // initial cash ₹100,000
        market.startAutoUpdate();

        try (Scanner sc = new Scanner(System.in)) {
            boolean exit = false;
            while (!exit) {
                System.out.println("\n=== STOCK TRADING SIMULATOR ===");
                System.out.println("1. Show Market Data");
                System.out.println("2. Buy Stock");
                System.out.println("3. Sell Stock");
                System.out.println("4. Show Portfolio Summary");
                System.out.println("5. Show Transaction History");
                System.out.println("6. Save Portfolio to File");
                System.out.println("7. Load Portfolio from File");
                System.out.println("8. Toggle Market Auto-Update");
                System.out.println("9. Exit");
                String opt = readLine(sc, "Choose option: ");

                switch (opt) {
                    case "1" -> market.printMarket();
                    case "2" -> { // Buy
                    market.printMarket();
                        String toBuy = readLine(sc, "Enter symbol to BUY: ").toUpperCase();
                    Stock bs = market.getStock(toBuy);
                    if (bs == null) {
                        System.out.println("Unknown symbol.");
                            // break not needed in rule switch if we return or just end block, 
                            // but here we just want to exit the case.
                            break; 
                    }
                        int buyQty = readInt(sc, "Enter quantity to buy: ");
                    if (buyQty <= 0) {
                        System.out.println("Invalid quantity.");
                            break;
                    }
                    double currentPrice = bs.price; // Capture price to avoid race condition
                    double cost = buyQty * currentPrice;
                    System.out.printf("Cost = ₹%.2f, Available cash = ₹%.2f\n", cost, portfolio.cash);
                    if (cost > portfolio.cash) {
                        System.out.println("Insufficient funds.");
                            break;
                    }
                    portfolio.buy(bs.symbol, buyQty, currentPrice);
                    System.out.println("Bought " + buyQty + " of " + bs.symbol + " @ ₹" + currentPrice);
                    }
                    case "3" -> { // Sell
                    if (portfolio.holdings.isEmpty()) {
                        System.out.println("No holdings to sell.");
                            break;
                    }
                    System.out.println("Your holdings:");
                    for (Holding h : portfolio.holdings) {
                        System.out.println(" - " + h);
                    }
                        String toSell = readLine(sc, "Enter symbol to SELL: ").toUpperCase();
                    Holding hold = portfolio.findHolding(toSell);
                    if (hold == null) {
                        System.out.println("You don't own that symbol.");
                            break;
                    }
                        int sellQty = readInt(sc, "Enter quantity to sell: ");
                    if (sellQty <= 0 || sellQty > hold.qty) {
                        System.out.println("Invalid quantity.");
                            break;
                    }
                    Stock ss = market.getStock(toSell);
                        double sellPrice = ss != null ? ss.price : readDouble(sc, "Enter sell price: ");
                    portfolio.sell(toSell, sellQty, sellPrice);
                    System.out.println("Sold " + sellQty + " of " + toSell + " @ ₹" + sellPrice);
                    }
                    case "4" -> {
                    System.out.println("\n--- PORTFOLIO SUMMARY ---");
                    System.out.printf("Cash: ₹%.2f\n", portfolio.cash);
                    System.out.println("Holdings:");
                    if (portfolio.holdings.isEmpty()) System.out.println("  (none)");
                    else {
                        for (Holding h : portfolio.holdings) {
                            Stock cur = market.getStock(h.symbol);
                            double curPrice = (cur != null) ? cur.price : 0.0;
                            double unreal = (curPrice - h.avgPrice) * h.qty;
                            System.out.printf("  %s | Qty: %d | Avg: ₹%.2f | Cur: ₹%.2f | Unrealized P/L: ₹%.2f\n",
                                    h.symbol, h.qty, h.avgPrice, curPrice, unreal);
                        }
                    }
                    System.out.printf("Unrealized P/L: ₹%.2f\n", portfolio.unrealizedPL(market.stocks));
                    System.out.printf("Realized P/L: ₹%.2f\n", portfolio.realizedPL());
                    }
                    case "5" -> {
                    System.out.println("\n--- TRANSACTION HISTORY ---");
                    if (portfolio.history.isEmpty()) System.out.println("No transactions yet.");
                    else {
                        for (Transaction t : portfolio.history) System.out.println(t);
                    }
                    }
                    case "6" -> {
                        String saveFile = readLine(sc, "Enter filename to save (e.g. portfolio.dat): ");
                    try {
                        Storage.savePortfolio(portfolio, saveFile);
                        System.out.println("Saved to " + saveFile);
                    } catch (IOException e) {
                        System.out.println("Save failed: " + e.getMessage());
                    }
                    }
                    case "7" -> {
                        String loadFile = readLine(sc, "Enter filename to load: ");
                    try {
                        Portfolio loaded = Storage.loadPortfolio(loadFile);
                        portfolio = loaded;
                        System.out.println("Portfolio loaded. Cash: ₹" + portfolio.cash + ", Holdings: " + portfolio.holdings.size());
                    } catch (IOException | ClassNotFoundException e) {
                        System.out.println("Load failed: " + e.getMessage());
                    }
                    }
                    case "8" -> {
                        if (market.scheduler != null && !market.scheduler.isShutdown()) {
                        market.stopAutoUpdate();
                        System.out.println("Market auto-update stopped.");
                    } else {
                        market.startAutoUpdate();
                        System.out.println("Market auto-update started.");
                    }
                    }
                    case "9" -> {
                    System.out.println("Exiting simulator...");
                    market.stopAutoUpdate();
                    exit = true;
                    }
                    default -> System.out.println("Invalid option.");
                }
            }
        }
    }
}
