package io.explainit.inference;

import java.io.Console;
import java.net.URI;

@FunctionalInterface
public interface CloudConsent {
    boolean approve(URI endpoint, String jsonPayload);

    static CloudConsent terminal() {
        return (endpoint, payload) -> {
            Console console = System.console();
            if (console == null) return false;
            console.printf("%nCloud request to %s%nExact JSON payload (review for secrets):%n%s%n",
                endpoint, payload);
            String answer = console.readLine("Type SEND to approve this one request, or anything else to cancel: ");
            return "SEND".equals(answer);
        };
    }
}
