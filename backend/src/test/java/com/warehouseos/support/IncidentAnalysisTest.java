package com.warehouseos.support;

import java.util.List;

import com.warehouseos.copilot.SupportDiagnostics;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IncidentAnalysisTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void rejectsInventedReferencesAndModelConfirmationIndependently() {
        var evidence = List.of(row(420,"JOB_EXECUTION","OBSERVED","{\"status\":\"QUEUED\"}"));
        for (var finding : List.of(new SupportDiagnostics.ModelFinding("PROCESS_BLOCKED","POSSIBLE",List.of(2)),
                new SupportDiagnostics.ModelFinding("PROCESS_BLOCKED","CONFIRMED",List.of(1)),
                new SupportDiagnostics.ModelFinding("PROCESS_BLOCKED","PROBABLE",List.of(1)))) {
            var response = new SupportDiagnostics.ModelAssessment("gemini-synthetic",List.of(finding));
            assertThatThrownBy(() -> IncidentAnalysis.modelFindings(response,evidence,false,10))
                    .isInstanceOf(SupportDiagnostics.ModelFailure.class).hasMessage("PROVIDER_INVALID_OUTPUT");
        }
    }

    @Test
    void requiresCurrentAndExplicitEvidenceForVerification() {
        var before = List.of(row(3,"JOB_EXECUTION","OBSERVED","{\"id\":\"42\",\"status\":\"QUEUED\"}"));
        var unrelated = List.of(row(4,"JOB_EXECUTION","OBSERVED","{\"id\":\"43\",\"status\":\"SUCCEEDED\"}"));
        var resolved = List.of(row(5,"JOB_EXECUTION","OBSERVED","{\"id\":\"42\",\"status\":\"SUCCEEDED\"}"));
        assertThat(IncidentAnalysis.compare(before,unrelated)).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(IncidentAnalysis.compare(before,before)).isEqualTo("UNRESOLVED");
        assertThat(IncidentAnalysis.compare(before,resolved)).isEqualTo("RESOLVED");
    }

    private IncidentAnalysis.Evidence row(long id,String source,String state,String facts) {
        return new IncidentAnalysis.Evidence(id,source,state,json.readTree(facts));
    }
}
