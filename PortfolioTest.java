/**
 * PortfolioTest.java
 * Simple unit test for Portfolio logic.
 */
public class PortfolioTest {
    public static void main(String[] args) {
        System.out.println("Running Portfolio Tests...");
        
        // Setup
        double initialCash = 10000.0;
        StockTradingApp.Portfolio p = new StockTradingApp.Portfolio(initialCash);
        
        // Test Buy
        String symbol = "TEST";
        int qty = 10;
        double price = 100.0;
        
        p.buy(symbol, qty, price);
        
        // Assertions
        assert p.cash == (initialCash - (qty * price)) : "Cash calculation incorrect";
        assert p.holdings.size() == 1 : "Holding not added";
        assert p.holdings.get(0).symbol.equals(symbol) : "Symbol mismatch";
        
        System.out.println("All tests passed!");
    }
}