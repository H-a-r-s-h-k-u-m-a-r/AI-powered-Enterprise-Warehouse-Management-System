from typing import Literal

from pydantic import BaseModel, ConfigDict, Field


Action = Literal["RETRY_JOB", "RETRY_INTEGRATION_MESSAGE", "REPLAY_SHIPMENT_DELIVERY", "REPLAN_WAVE"]


class Candidate(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    ordinal: int = Field(ge=1, le=12)
    action: Action


class RecoveryInput(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    candidates: list[Candidate] = Field(min_length=1, max_length=12)


class RecoveryProposal(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    selection: Candidate | None


PROMPT_REVISION = "recovery-selector-v1"
PROMPT = (
    "Select one reviewed recovery option from the JSON candidates for a human operator. "
    "Copy the ordinal and action together from exactly one candidate. "
    "Use a null selection if the choices are ambiguous. "
    "Return only the schema fields. Never invent identifiers, parameters, or actions."
)


def validate_proposal(item: RecoveryInput, proposal: RecoveryProposal) -> RecoveryProposal:
    if proposal.selection is not None and proposal.selection not in item.candidates:
        raise ValueError("Unregistered candidate selection")
    return proposal
