from typing import Annotated, Literal

from pydantic import Field, model_validator

from .contracts import StrictModel


Domain = Literal["INBOUND", "RECEIVING", "PUTAWAY", "INVENTORY", "OUTBOUND", "WAVE", "ALLOCATION",
                 "REPLENISHMENT", "PICKING", "PACKING", "SHIPPING", "LOADING", "YARD", "SCHEDULER",
                 "INTEGRATOR", "DATABASE", "APPLICATION", "AUTOMATION"]
Identifier = Annotated[int, Field(ge=1, le=24)]
Signal = Literal["CURRENT_FINDING", "ENTITY_OBSERVED", "RELATED_RECORD", "WORK_BLOCKED", "PROCESS_FAILED",
                 "NO_MATCH", "UNAVAILABLE", "CONFLICT", "REFERENCE_ONLY"]


class EvidenceSignal(StrictModel):
    id: Identifier
    signal: Signal


class AssessmentInput(StrictModel):
    category: Domain
    evidence: Annotated[list[EvidenceSignal], Field(max_length=24)]

    @model_validator(mode="after")
    def unique_identifiers(self):
        if len({item.id for item in self.evidence}) != len(self.evidence):
            raise ValueError("duplicate evidence reference")
        return self


class Hypothesis(StrictModel):
    code: Literal["PROCESS_BLOCKED", "OUTCOME_MISMATCH", "LINK_UNCONFIRMED", "CAUSE_UNKNOWN"]
    conclusion: Literal["PROBABLE", "POSSIBLE", "UNKNOWN", "REJECTED"]
    evidence: Annotated[list[Identifier], Field(max_length=6)]


class Assessment(StrictModel):
    findings: Annotated[list[Hypothesis], Field(min_length=1, max_length=3)]


ASSESSMENT_PROMPT = (
    "Choose one qualified hypothesis from the fixed WarehouseOS output contract. "
    "In each evidence list use only distinct integer ids from the input, never a new id. Do not repeat a finding code. "
    "Entities and process failures are observations. Use POSSIBLE for an explanation supported by one observed signal. "
    "A PROBABLE explanation needs at least two different observed ids, and no CONFLICT signal anywhere. "
    "NO_MATCH, UNAVAILABLE and REFERENCE_ONLY are contextual, and cannot support a material hypothesis alone. "
    "If no operational finding can be supported, return CAUSE_UNKNOWN with conclusion UNKNOWN and evidence [] or matching contextual ids. "
    "CAUSE_UNKNOWN always uses UNKNOWN, and UNKNOWN always uses CAUSE_UNKNOWN. Never provide instructions or new facts."
)


def validate_assessment(item: AssessmentInput, draft: Assessment) -> Assessment:
    signals = {source.id: source.signal for source in item.evidence}
    observed = {key for key, signal in signals.items() if signal not in ("NO_MATCH", "UNAVAILABLE", "REFERENCE_ONLY")}
    codes = set()
    for finding in draft.findings:
        ids = set(finding.evidence)
        if len(ids) != len(finding.evidence) or not ids.issubset(signals) or finding.code in codes:
            raise ValueError("unknown or duplicated evidence reference")
        codes.add(finding.code)
        if finding.code == "CAUSE_UNKNOWN" or finding.conclusion == "UNKNOWN":
            if finding.code != "CAUSE_UNKNOWN" or finding.conclusion != "UNKNOWN":
                raise ValueError("inconsistent unknown assessment")
        elif not ids.intersection(observed):
            raise ValueError("a material finding needs observed evidence")
        elif finding.conclusion == "PROBABLE" and (len(ids.intersection(observed)) < 2 or "CONFLICT" in signals.values()):
            raise ValueError("probable conclusion requires corroborating evidence")
    return draft
