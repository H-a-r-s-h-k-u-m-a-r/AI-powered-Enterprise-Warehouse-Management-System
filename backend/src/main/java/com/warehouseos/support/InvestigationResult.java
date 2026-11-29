package com.warehouseos.support;

import java.util.List;
import java.util.Map;

record InvestigationResult(String status, String code, List<IncidentFacts.Fact> facts,
                           List<Finding> findings, Report report) {
    record Link(long evidenceId, String relationship) {}
    record Finding(String code, String conclusion, String basis, String provider, Integer latency, List<Link> links) {}
    record Report(Map<String,Object> impact, Map<String,Object> resolution, String verification) {}

    static InvestigationResult collected(List<IncidentFacts.Fact> facts) {
        boolean found = facts.stream().anyMatch(item -> "OBSERVED".equals(item.observation()));
        return new InvestigationResult(found ? "SUCCEEDED" : "NO_MATCH", found ? "EVIDENCE_COLLECTED" : "NO_MATCHING_EVIDENCE",
                facts, List.of(), null);
    }

    static InvestigationResult failed(String status, String code) {
        return new InvestigationResult(status, code, List.of(), List.of(), null);
    }
}
