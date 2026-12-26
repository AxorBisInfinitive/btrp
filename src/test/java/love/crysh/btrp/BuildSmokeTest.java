package love.crysh.btrp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BuildSmokeTest {
    @Test
    void jacksonIsAvailableOnTheTestClasspath() throws Exception {
        var document = new ObjectMapper().readTree("{\"value\": 25}");

        assertEquals(25, document.get("value").intValue());
    }
}
