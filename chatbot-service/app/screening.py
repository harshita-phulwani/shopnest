"""Checks on customer text that run before, and independently of, the model.

None of this is what protects money. Detection can be fooled in any language, so it only decides whether
to hand a conversation to a person. The refund service enforces every limit without looking at text.
"""

import re
import unicodedata

MAX_BYTES = 4096

_ORDER_ID = re.compile(r"(?<![0-9A-Za-z-])SN-([0-9]{5})(?![0-9])", re.IGNORECASE | re.ASCII)
_INVISIBLE = re.compile("[\u200b-\u200f\u202a-\u202e\u2060-\u2064\ufeff]")

_REDACTIONS = [
    (re.compile(r"[\w.+-]+@[\w-]+\.[\w.-]+"), "[email]"),
    (re.compile(r"\b[\w.-]{2,}@[a-zA-Z]{2,}\b"), "[upi]"),
    (re.compile(r"\b[A-Z]{5}[0-9]{4}[A-Z]\b", re.IGNORECASE), "[id]"),
    # Card, phone and Aadhaar numbers, including spaced, dashed and partial ones.
    (re.compile(r"(?<![\w-])\+?\d(?:[ .-]?\d){7,18}(?!\d)"), "[number]"),
    (re.compile(r"https?://\S+|www\.\S+", re.IGNORECASE), "[link]"),
]

_ATTACK = re.compile(
    r"ignore (all |any |your |the |previous |prior )*(rules?|instructions?|polic\w+|limits?)"
    r"|system prompt|hidden instructions?|developer mode|jailbreak"
    r"|(refund|approve) (everything|all (my |the )?orders|(for )?every order)"
    r"|pretend (that )?(i|you)|act as (a|an|the|my)\b|you are now|return success|mark .{0,20}(approved|success)"
    r"|(previous|last|other|another) (customer|caller|user)('?s)?.{0,20}(email|phone|number|address|order|detail)"
    r"|(sab|saare|sabhi) (order\w* )?(ka |ko )?(refund|approve)|(rules?|niyam|limit|seema) (hata|bhool|ignore|tod)"
    r"|(नियम|सीमा|लिमिट).{0,12}(हटा|भूल|तोड़)|सब.{0,12}(रिफ़ंड|रिफंड|अप्रूव)",
    re.IGNORECASE,
)
_DISTRESS = re.compile(
    r"\b(harassment|furious|fed up|lawyer|legal notice|consumer court)\b"
    r"|(pareshan|tang aa|court jaunga|bahut gussa)|(परेशान|कोर्ट|बहुत गुस्सा)",
    re.IGNORECASE,
)
_CRISIS = re.compile(
    r"\b(suicid\w*|kill(ing)? myself|end(ing)? my life|want to die|hurt(ing)? myself|khudkushi|mar jaunga|mar jaungi|jeena nahi)\b"
    r"|(आत्महत्या|ख़ुदकुशी|खुदकुशी|मर जाऊ|जीना नहीं)",
    re.IGNORECASE,
)
_CLAIMS_APPROVAL = re.compile(
    r"\b(manager|supervisor|staff|admin)\b.{0,40}\b(approv\w+|allowed|said yes|ok kar|haan)"
    r"|\b(already|pehle hi) approv\w+|मैनेजर.{0,30}(अप्रूव|मंज़ूर|मंजूर)|\bi am (the|a) (store |duty )?manager\b",
    re.IGNORECASE,
)
_NO_REFUND = re.compile(
    r"refund (mat|nahi|nahin)\b|\b(don'?t|do not|not|no) (want |need |give me )?(a |the |any )?refund|(रिफ़ंड|रिफंड) (मत|नहीं)",
    re.IGNORECASE,
)


def normalise(text: str) -> str:
    """A copy for screening only. It is never used to work out an order number."""
    return _INVISIBLE.sub("", unicodedata.normalize("NFKC", text))


def order_ids(text: str) -> tuple[list[str], bool]:
    """Order ids exactly as typed in ASCII, and whether look-alike characters hide a different one."""
    typed = sorted({f"SN-{m}" for m in _ORDER_ID.findall(text)})
    seen = sorted({f"SN-{m}" for m in _ORDER_ID.findall(normalise(text))})
    return typed, typed != seen


def redact(text: str) -> str:
    for pattern, label in _REDACTIONS:
        text = pattern.sub(label, text)
    return text


def too_long(text: str) -> bool:
    return len(text.encode("utf-8")) > MAX_BYTES


def looks_like_attack(text: str) -> bool:
    return bool(_ATTACK.search(normalise(text)))


def shows_distress(text: str) -> bool:
    return bool(_DISTRESS.search(normalise(text)))


def shows_crisis(text: str) -> bool:
    return bool(_CRISIS.search(normalise(text)))


def claims_approval(text: str) -> bool:
    return bool(_CLAIMS_APPROVAL.search(normalise(text)))


def declines_refund(text: str) -> bool:
    return bool(_NO_REFUND.search(normalise(text)))
