package com.idm.test.runner;

import com.idm.test.engine.result.SecretValues;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("run.log")
class RunLogTest {

    @TempDir
    Path temp;

    @Test
    @DisplayName("A value added to the run's secrets after the log started is masked in it (ITF-33)")
    void testRunLogMasksPasswordAddedDuringRun() throws Exception {
        SecretValues live = new SecretValues();
        Path file = temp.resolve("run.log");

        try (RunLog log = RunLog.start(file, false, SecretMask.of(Map.of(), Map.of()).with(live))) {
            live.add("Gen3rated-Pass!");
            LoggerFactory.getLogger("com.idm.test.connector.rest.client.IdmRestConnector")
                    .info("sending {\"newValue\":\"Gen3rated-Pass!\"}");
        }

        assertThat(Files.readString(file)).contains("sending").contains("****").doesNotContain("Gen3rated-Pass!");
    }
}
