"""Only operator-supplied audio. Capability labels do not imply radio decoding."""

from enum import Enum
from typing import Protocol


class Interface(str, Enum):
    WEBRTC = "WebRTC"
    ROIP = "RoIP"
    P25_I = "P25 Phase I"
    P25_II = "P25 Phase II"
    TETRA = "TETRA"
    DMR_II = "DMR Tier II"
    DMR_III = "DMR Tier III"
    FM = "Analogue FM"
    SIP = "SIP"


class ApprovedSource(Protocol):
    def capabilities(self) -> list[str]: ...
    def read_pcm(self, count: int) -> bytes: ...
    def close(self) -> None: ...


# A documented WebRTC publisher is the only enabled ingress.
ENABLED = {Interface.WEBRTC}
