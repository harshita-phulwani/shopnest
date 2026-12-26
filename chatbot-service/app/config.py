"""Settings from the environment. The service has no database, no gateway key and no signing key."""

import os
from dataclasses import dataclass


@dataclass(frozen=True)
class Settings:
    backend_url: str
    service_token: str
    intent_provider: str = "rules"  # rules, bedrock or openai_compatible
    intent_model: str = ""
    intent_base_url: str = ""
    intent_api_key: str = ""
    aws_region: str = "ap-south-1"
    intent_timeout: float = 3.0


def load() -> Settings:
    token = os.environ.get("CHATBOT_SERVICE_TOKEN", "")
    if len(token) < 16:
        raise RuntimeError("CHATBOT_SERVICE_TOKEN must be set to at least 16 characters")
    return Settings(
        backend_url=os.environ.get("BACKEND_URL", "http://localhost:8080"),
        service_token=token,
        intent_provider=os.environ.get("INTENT_PROVIDER") or "rules",
        intent_model=os.environ.get("INTENT_MODEL", ""),
        intent_base_url=os.environ.get("INTENT_BASE_URL", ""),
        intent_api_key=os.environ.get("INTENT_API_KEY", ""),
        aws_region=os.environ.get("AWS_REGION") or "ap-south-1",
    )
