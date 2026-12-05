package dev.agentrelay;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:agentrelay-bootstrap;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=agentrelay",
        "spring.datasource.password=agentrelay",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "agentrelay.messaging.enabled=false"
})
class AgentRelayApplicationTest {
    @Test
    void contextLoadsAndRunsMigrations() {
    }
}
