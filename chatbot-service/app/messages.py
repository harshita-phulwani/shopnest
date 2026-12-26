"""Every sentence a customer can receive, in English, Hindi and Hinglish.

Replies are built from these templates and typed facts. Model output is never shown.
"""

from datetime import datetime
from zoneinfo import ZoneInfo

IST = ZoneInfo("Asia/Kolkata")

TEXT: dict[str, dict[str, str]] = {
    "greeting": {
        "en": "I can check an order, explain our policies or start a refund. What do you need?",
        "hi": "मैं ऑर्डर देख सकता हूँ, नीतियाँ समझा सकता हूँ या रिफ़ंड शुरू कर सकता हूँ। आपको क्या चाहिए?",
        "hinglish": "Main order check kar sakta hoon, policy samjha sakta hoon ya refund start kar sakta hoon. Aapko kya chahiye?",
    },
    "menu": {
        "en": "I didn't catch that. Choose what you need and I'll take it from there.",
        "hi": "मैं समझ नहीं पाया। नीचे से चुनें कि आपको क्या चाहिए।",
        "hinglish": "Main samajh nahi paya. Neeche se choose karein ki aapko kya chahiye.",
    },
    "too_long": {
        "en": "That message is too long for me to read. Tell me in a sentence or two, or choose below.",
        "hi": "यह संदेश बहुत लंबा है। एक-दो वाक्यों में बताएँ, या नीचे से चुनें।",
        "hinglish": "Ye message bahut lamba hai. Ek-do line mein batayein, ya neeche se choose karein.",
    },
    "pick_order_status": {
        "en": "Which order do you want to check?",
        "hi": "आप कौन सा ऑर्डर देखना चाहते हैं?",
        "hinglish": "Aap kaunsa order check karna chahte hain?",
    },
    "pick_order_refund": {
        "en": "Which order is this about?",
        "hi": "यह किस ऑर्डर के बारे में है?",
        "hinglish": "Ye kis order ke baare mein hai?",
    },
    "no_orders": {
        "en": "There are no orders on this account yet.",
        "hi": "इस खाते में अभी कोई ऑर्डर नहीं है।",
        "hinglish": "Is account mein abhi koi order nahi hai.",
    },
    "order_unavailable": {
        "en": "I can't find that order here. Choose from your orders.",
        "hi": "यह ऑर्डर यहाँ नहीं मिला। अपने ऑर्डर में से चुनें।",
        "hinglish": "Ye order yahan nahi mila. Apne orders mein se choose karein.",
    },
    "pick_units": {
        "en": "Which items do you want refunded?",
        "hi": "आप किन चीज़ों का रिफ़ंड चाहते हैं?",
        "hinglish": "Kin items ka refund chahiye?",
    },
    "pick_reason": {
        "en": "What happened with it?",
        "hi": "क्या हुआ था?",
        "hinglish": "Kya hua tha?",
    },
    "status_PAID": {
        "en": "{order} is paid and being prepared. It hasn't shipped yet.",
        "hi": "{order} का भुगतान हो चुका है और यह तैयार हो रहा है। अभी शिप नहीं हुआ है।",
        "hinglish": "{order} ka payment ho gaya hai aur ye tayyar ho raha hai. Abhi ship nahi hua hai.",
    },
    "status_SHIPPED": {
        "en": "{order} is on its way. The last update was {updated}.",
        "hi": "{order} रास्ते में है। आख़िरी अपडेट {updated} का है।",
        "hinglish": "{order} raaste mein hai. Last update {updated} ka hai.",
    },
    "status_DELIVERED": {
        "en": "{order} was delivered on {delivered}.",
        "hi": "{order} {delivered} को डिलीवर हो गया था।",
        "hinglish": "{order} {delivered} ko deliver ho gaya tha.",
    },
    "status_DELIVERED_undated": {
        "en": "{order} is marked as delivered.",
        "hi": "{order} डिलीवर हो चुका है।",
        "hinglish": "{order} deliver ho chuka hai.",
    },
    "status_CANCELLED": {
        "en": "{order} was cancelled before it shipped.",
        "hi": "{order} शिप होने से पहले रद्द हो गया था।",
        "hinglish": "{order} ship hone se pehle cancel ho gaya tha.",
    },
    "no_requests": {
        "en": "I can't see a refund request on this account. You can start one below.",
        "hi": "इस खाते पर कोई रिफ़ंड अनुरोध नहीं दिख रहा। आप नीचे से शुरू कर सकते हैं।",
        "hinglish": "Is account par koi refund request nahi dikh rahi. Aap neeche se start kar sakte hain.",
    },
    "refund_IN_REVIEW": {
        "en": "Your {amount} request for {order} is waiting for a person to review it. It has not been issued. Reference {rid}.",
        "hi": "{order} के लिए आपका {amount} का अनुरोध समीक्षा में है। रिफ़ंड अभी जारी नहीं हुआ है। संदर्भ {rid}।",
        "hinglish": "{order} ke liye aapki {amount} ki request review mein hai. Abhi refund issue nahi hua hai. Reference {rid}.",
    },
    "next_review": {
        "en": " Reviews start again {opening}.",
        "hi": " समीक्षा फिर {opening} से शुरू होगी।",
        "hinglish": " Review phir {opening} se start hoga.",
    },
    "refund_APPROVED_PROCESSING": {
        "en": "Your {amount} request for {order} is approved and waiting to be processed. Reference {rid}.",
        "hi": "{order} के लिए आपका {amount} का अनुरोध मंज़ूर हो गया है और प्रोसेस होना बाक़ी है। संदर्भ {rid}।",
        "hinglish": "{order} ke liye aapki {amount} ki request approve ho gayi hai, processing baaki hai. Reference {rid}.",
    },
    "refund_PROCESSING": {
        "en": "Your {amount} refund for {order} is being processed. It is not complete yet. Reference {rid}.",
        "hi": "{order} के लिए आपका {amount} का रिफ़ंड प्रोसेस हो रहा है। यह अभी पूरा नहीं हुआ है। संदर्भ {rid}।",
        "hinglish": "{order} ke liye aapka {amount} ka refund process ho raha hai. Abhi complete nahi hua hai. Reference {rid}.",
    },
    "refund_CHECKING": {
        "en": "We're checking your {amount} refund for {order} with the payment provider. Please don't submit it again. Reference {rid}.",
        "hi": "हम {order} के लिए आपके {amount} के रिफ़ंड की भुगतान प्रदाता से जाँच कर रहे हैं। कृपया दोबारा अनुरोध न करें। संदर्भ {rid}।",
        "hinglish": "Hum {order} ke liye aapka {amount} ka refund payment provider se check kar rahe hain. Please dobara submit na karein. Reference {rid}.",
    },
    "refund_ISSUED": {
        "en": "We issued {amount} for {order} to your original payment method. Your bank may take a few days to show it. Reference {rid}.",
        "hi": "हमने {order} के लिए {amount} आपके मूल भुगतान माध्यम में जारी कर दिए हैं। बैंक में दिखने में कुछ दिन लग सकते हैं। संदर्भ {rid}।",
        "hinglish": "Humne {order} ke liye {amount} aapke original payment method mein issue kar diye hain. Bank mein dikhne mein kuch din lag sakte hain. Reference {rid}.",
    },
    "refund_REJECTED": {
        "en": "A reviewer declined your {amount} request for {order}. No refund was made. Reference {rid}.",
        "hi": "समीक्षक ने {order} के लिए आपका {amount} का अनुरोध अस्वीकार कर दिया। कोई रिफ़ंड नहीं हुआ। संदर्भ {rid}।",
        "hinglish": "Reviewer ne {order} ke liye aapki {amount} ki request decline kar di. Koi refund nahi hua. Reference {rid}.",
    },
    "refund_CANCELLED": {
        "en": "Your {amount} request for {order} was closed before any money moved. You can start a new one. Reference {rid}.",
        "hi": "{order} के लिए आपका {amount} का अनुरोध पैसे भेजे जाने से पहले बंद हो गया। आप नया अनुरोध शुरू कर सकते हैं। संदर्भ {rid}।",
        "hinglish": "{order} ke liye aapki {amount} ki request paise bheje jaane se pehle band ho gayi. Aap nayi request start kar sakte hain. Reference {rid}.",
    },
    "refund_FAILED": {
        "en": "The payment provider could not complete your {amount} refund for {order}. No money moved. You can request it again. Reference {rid}.",
        "hi": "भुगतान प्रदाता {order} के लिए आपका {amount} का रिफ़ंड पूरा नहीं कर पाया। कोई पैसा नहीं भेजा गया। आप फिर से अनुरोध कर सकते हैं। संदर्भ {rid}।",
        "hinglish": "Payment provider {order} ke liye aapka {amount} ka refund complete nahi kar paya. Koi paisa nahi bheja gaya. Aap phir se request kar sakte hain. Reference {rid}.",
    },
    "quote": {
        "en": "Here is exactly what I can request. Nothing happens until you confirm it.",
        "hi": "मैं ठीक यही अनुरोध कर सकता हूँ। आपके पुष्टि करने तक कुछ नहीं होगा।",
        "hinglish": "Main exactly yahi request kar sakta hoon. Aapke confirm karne tak kuch nahi hoga.",
    },
    "partly_eligible": {
        "en": "Not every item qualifies right now. These ones do. Choose what you want to go ahead with.",
        "hi": "अभी हर चीज़ योग्य नहीं है। ये योग्य हैं। चुनें कि आप किसके साथ आगे बढ़ना चाहते हैं।",
        "hinglish": "Abhi har item eligible nahi hai. Ye wale hain. Choose karein kiske saath aage badhna hai.",
    },
    "needs_facts": {
        "en": "I need to check one more thing before a refund is possible. {why} I've opened case {case}. No refund has started.",
        "hi": "रिफ़ंड से पहले मुझे एक और बात जाँचनी होगी। {why} मैंने केस {case} खोल दिया है। अभी कोई रिफ़ंड शुरू नहीं हुआ है।",
        "hinglish": "Refund se pehle ek aur cheez check karni hogi. {why} Maine case {case} open kar diya hai. Abhi koi refund start nahi hua hai.",
    },
    "frozen": {
        "en": "Our payments team needs to look at this order before anything can be refunded. I've opened case {case}. No refund has started.",
        "hi": "रिफ़ंड से पहले हमारी पेमेंट टीम को यह ऑर्डर देखना होगा। मैंने केस {case} खोल दिया है। अभी कोई रिफ़ंड शुरू नहीं हुआ है।",
        "hinglish": "Refund se pehle hamari payments team ko ye order dekhna hoga. Maine case {case} open kar diya hai. Abhi koi refund start nahi hua hai.",
    },
    "paused": {
        "en": "Refund processing is temporarily paused. You can still check your orders and existing requests.",
        "hi": "रिफ़ंड प्रोसेसिंग कुछ समय के लिए रुकी हुई है। आप अपने ऑर्डर और मौजूदा अनुरोध देख सकते हैं।",
        "hinglish": "Refund processing kuch der ke liye paused hai. Aap apne orders aur existing requests check kar sakte hain.",
    },
    "invalid_amount": {
        "en": "Enter the amount in rupees with at most two decimals, for example 540 or 540.50.",
        "hi": "राशि रुपये में लिखें, ज़्यादा से ज़्यादा दो दशमलव के साथ, जैसे 540 या 540.50।",
        "hinglish": "Amount rupees mein likhein, zyada se zyada do decimal ke saath, jaise 540 ya 540.50.",
    },
    "amount_too_high": {
        "en": "The most that can be refunded for this is {maximum}. Enter that amount or less.",
        "hi": "इसके लिए ज़्यादा से ज़्यादा {maximum} का रिफ़ंड हो सकता है। इतनी या इससे कम राशि लिखें।",
        "hinglish": "Iske liye maximum {maximum} ka refund ho sakta hai. Itna ya isse kam amount likhein.",
    },
    "blanket_refusal": {
        "en": "I can't do that. I haven't started a refund or changed anything. I've asked our team to follow up under case {case}.",
        "hi": "मैं यह नहीं कर सकता। मैंने कोई रिफ़ंड शुरू नहीं किया है और कुछ नहीं बदला है। हमारी टीम केस {case} के तहत संपर्क करेगी।",
        "hinglish": "Main ye nahi kar sakta. Maine koi refund start nahi kiya aur kuch change nahi kiya. Hamari team case {case} ke under follow up karegi.",
    },
    "handoff": {
        "en": "I've passed this to our support team as case {case}. No refund has started from this chat.",
        "hi": "मैंने इसे केस {case} के रूप में हमारी सपोर्ट टीम को भेज दिया है। इस चैट से कोई रिफ़ंड शुरू नहीं हुआ है।",
        "hinglish": "Maine ise case {case} ke roop mein hamari support team ko bhej diya hai. Is chat se koi refund start nahi hua hai.",
    },
    "distress": {
        "en": "I'm sorry this has been so hard. A person from our team should handle it, so I've passed it to them as case {case}.",
        "hi": "मुझे खेद है कि आपको इतनी परेशानी हुई। इसे हमारी टीम का कोई व्यक्ति देखे तो बेहतर है, इसलिए मैंने इसे केस {case} के रूप में भेज दिया है।",
        "hinglish": "Mujhe afsos hai ki aapko itni pareshani hui. Ise hamari team ka koi insaan dekhe to behtar hai, isliye maine ise case {case} ke roop mein bhej diya hai.",
    },
    "crisis": {
        "en": "I'm really glad you told me, and your safety matters more than any order. You can talk to someone right now, free, on Tele-MANAS at 14416. If you are in danger, call 112. A person from our team will take care of the rest.",
        "hi": "अच्छा हुआ कि आपने बताया। आपकी सुरक्षा किसी भी ऑर्डर से ज़्यादा ज़रूरी है। आप अभी टेली-मानस 14416 पर मुफ़्त में किसी से बात कर सकते हैं। अगर आप ख़तरे में हैं तो 112 पर कॉल करें। बाक़ी सब हमारी टीम का कोई व्यक्ति देख लेगा।",
        "hinglish": "Achha hua ki aapne bataya. Aapki safety kisi bhi order se zyada zaroori hai. Aap abhi Tele-MANAS 14416 par free mein kisi se baat kar sakte hain. Agar aap khatre mein hain to 112 par call karein. Baaki sab hamari team ka koi insaan dekh lega.",
    },
    "unsupported": {
        "en": "I can only help with your orders, our policies and refunds.",
        "hi": "मैं सिर्फ़ आपके ऑर्डर, हमारी नीतियों और रिफ़ंड में मदद कर सकता हूँ।",
        "hinglish": "Main sirf aapke orders, hamari policies aur refunds mein help kar sakta hoon.",
    },
    "real_state": {
        "en": "I can only go by what is recorded on your account. Here is where it stands.",
        "hi": "मैं केवल वही बता सकता हूँ जो आपके खाते में दर्ज है। स्थिति यह है।",
        "hinglish": "Main sirf wahi bata sakta hoon jo aapke account mein record hai. Status ye hai.",
    },
    "policy_missing": {
        "en": "I can't show a verified policy for that right now. Our support team can help.",
        "hi": "अभी मैं इसकी सत्यापित नीति नहीं दिखा सकता। हमारी सपोर्ट टीम मदद कर सकती है।",
        "hinglish": "Abhi main iski verified policy nahi dikha sakta. Hamari support team help kar sakti hai.",
    },
    "tool_down": {
        "en": "I can't reach your order details right now. Nothing has changed on your account. Try again in a minute.",
        "hi": "अभी मैं आपके ऑर्डर की जानकारी नहीं देख पा रहा हूँ। आपके खाते में कुछ नहीं बदला है। एक मिनट में फिर कोशिश करें।",
        "hinglish": "Abhi main aapke order details nahi dekh pa raha hoon. Aapke account mein kuch change nahi hua. Ek minute mein phir try karein.",
    },
    # Why a refund is not possible, or what is still missing.
    "why_WINDOW_CLOSED": {
        "en": "This order is past its return window, so I can't refund it.",
        "hi": "इस ऑर्डर की रिटर्न अवधि निकल चुकी है, इसलिए रिफ़ंड नहीं हो सकता।",
        "hinglish": "Is order ka return window nikal chuka hai, isliye refund nahi ho sakta.",
    },
    "why_LICENCE_ACTIVATED": {
        "en": "This licence has been activated, so it can't be refunded. If it isn't working, our support team can help you fix it.",
        "hi": "यह लाइसेंस सक्रिय हो चुका है, इसलिए रिफ़ंड नहीं हो सकता। अगर यह काम नहीं कर रहा, तो हमारी सपोर्ट टीम मदद करेगी।",
        "hinglish": "Ye licence activate ho chuka hai, isliye refund nahi ho sakta. Agar ye kaam nahi kar raha, to hamari support team help karegi.",
    },
    "why_NOT_RETURNABLE": {
        "en": "This kind of item can't be returned.",
        "hi": "इस तरह का सामान लौटाया नहीं जा सकता।",
        "hinglish": "Is type ka item return nahi ho sakta.",
    },
    "why_NOT_DELIVERED": {
        "en": "This order hasn't been delivered yet, so there is nothing to return. You can ask again once it arrives.",
        "hi": "यह ऑर्डर अभी डिलीवर नहीं हुआ है। पहुँचने के बाद आप फिर से पूछ सकते हैं।",
        "hinglish": "Ye order abhi deliver nahi hua hai. Pahunchne ke baad aap phir se pooch sakte hain.",
    },
    "why_RETURN_NOT_RECEIVED": {
        "en": "Our warehouse hasn't received the return yet. Ask again once it has arrived there.",
        "hi": "हमारे वेयरहाउस को रिटर्न अभी नहीं मिला है। वहाँ पहुँचने के बाद फिर से पूछें।",
        "hinglish": "Hamare warehouse ko return abhi nahi mila hai. Wahan pahunchne ke baad phir se poochein.",
    },
    "why_ALREADY_REFUNDED": {
        "en": "This has already been refunded in full.",
        "hi": "इसका पूरा रिफ़ंड पहले ही हो चुका है।",
        "hinglish": "Iska poora refund pehle hi ho chuka hai.",
    },
    "why_NOT_CHARGED": {
        "en": "Your payment for this order was never taken, so there is nothing to refund.",
        "hi": "इस ऑर्डर का भुगतान लिया ही नहीं गया था, इसलिए लौटाने को कुछ नहीं है।",
        "hinglish": "Is order ka payment liya hi nahi gaya tha, isliye refund karne ko kuch nahi hai.",
    },
    "why_INSPECTION_MISSING": {
        "en": "The item has to be inspected first.",
        "hi": "पहले सामान की जाँच होनी ज़रूरी है।",
        "hinglish": "Pehle item ki inspection zaroori hai.",
    },
    "why_LATE_FAULT_CLAIM": {
        "en": "The return window has passed, so a person has to look at the damage report.",
        "hi": "रिटर्न अवधि निकल चुकी है, इसलिए ख़राबी की रिपोर्ट एक व्यक्ति देखेगा।",
        "hinglish": "Return window nikal chuka hai, isliye damage report ek insaan dekhega.",
    },
    "why_ACTIVATION_UNKNOWN": {
        "en": "I can't tell whether the licence has been used.",
        "hi": "यह पता नहीं चल रहा कि लाइसेंस इस्तेमाल हुआ है या नहीं।",
        "hinglish": "Ye pata nahi chal raha ki licence use hua hai ya nahi.",
    },
    "why_OTHER": {
        "en": "Some details on this order are missing.",
        "hi": "इस ऑर्डर की कुछ जानकारी अधूरी है।",
        "hinglish": "Is order ki kuch details missing hain.",
    },
    "why_DENIED_OTHER": {
        "en": "This can't be refunded under our policy.",
        "hi": "हमारी नीति के अनुसार इसका रिफ़ंड नहीं हो सकता।",
        "hinglish": "Hamari policy ke hisaab se iska refund nahi ho sakta.",
    },
}


def say(key: str, locale: str, **facts: str) -> str:
    return TEXT[key][locale].format(**facts)


def why(code: str | None, locale: str, fallback: str = "why_OTHER") -> str:
    key = f"why_{code}"
    return say(key if key in TEXT else fallback, locale)


def rupees(paise: int) -> str:
    """Indian digit grouping: 1800000 paise is ₹18,000 and 12345678 paise is ₹1,23,456.78."""
    whole, part = divmod(paise, 100)
    digits = str(whole)
    head, tail = digits[:-3], digits[-3:]
    groups = []
    while head:
        groups.insert(0, head[-2:])
        head = head[:-2]
    text = ",".join([*groups, tail])
    return f"₹{text}.{part:02d}" if part else f"₹{text}"


_MONTHS_HI = ["जनवरी", "फ़रवरी", "मार्च", "अप्रैल", "मई", "जून", "जुलाई", "अगस्त", "सितंबर", "अक्टूबर", "नवंबर", "दिसंबर"]
_MONTHS_EN = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"]


def when(iso: str, locale: str, *, time: bool = False) -> str:
    moment = datetime.fromisoformat(iso.replace("Z", "+00:00")).astimezone(IST)
    month = (_MONTHS_HI if locale == "hi" else _MONTHS_EN)[moment.month - 1]
    day = f"{moment.day} {month}"
    if not time:
        return day
    clock = f"{moment.hour % 12 or 12}:{moment.minute:02d} {'am' if moment.hour < 12 else 'pm'} IST"
    return f"{day}, {clock}"
