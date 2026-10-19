package io.sovereign.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Sovereign: the dealing-period engine for Northbank Private Credit Fund I.
 *
 * <p>This class, and the application module around it, exists to host the domain — not to be it.
 * Every number Sovereign produces is computed in {@code sovereign-domain}, which has no Spring,
 * no JDBC and no Jackson in it, and which can be exercised end to end in a unit test with no
 * container. What lives here is the plumbing: HTTP, transactions, SQL and the two simulators that
 * stand in for a bank and a transfer agent.
 */
@SpringBootApplication
@EnableTransactionManagement
public class SovereignApplication {

    public static void main(String[] args) {
        SpringApplication.run(SovereignApplication.class, args);
    }
}
