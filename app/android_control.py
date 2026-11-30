from __future__ import annotations

import json
import re
from dataclasses import dataclass
from typing import Any, Callable


@dataclass(frozen=True)
class AndroidAction:
    action: str
    parameters: dict[str, Any]
    requires_confirmation: bool = False


_OPEN_APP = re.compile(
    r"^(?:s'il te plaît[, ]*)?(?P<verb>lance|ouvre|démarre|demarre)(?:-moi| moi)?\s+"
    r"(?:l'application\s+|l'app\s+)?(?P<app>[\w][\w .+'’-]{0,59})[.!? ]*$",
    re.IGNORECASE,
)
_APP_CHOICE_FOLLOWUP = re.compile(
    r"^(?:ouvre|lance)(?:-moi)?\s+"
    r"(?:celle|celui|l['’]application|l['’]app)\s+"
    r"(?:que tu veux|qui (?:te|vous) (?:convient|semble)|au choix)"
    r"[.!? ]*$",
    re.IGNORECASE,
)
_DEVICE_BATTERY = re.compile(
    r"^(?:(?:donne|affiche|indique|lis|vérifie|verifie)\b.{0,80}"
    r"\b(?:pourcentage|niveau|état|etat)\b.{0,50}\b(?:batterie|charge)\b"
    r"|(?:quel|quelle)\b.{0,80}\b(?:niveau|pourcentage|charge)\b.{0,40}\b"
    r"(?:batterie|téléphone|telephone)\b)[.!? ]*$",
    re.IGNORECASE,
)
_SET_ALARM = re.compile(
    r"^(?:règle|regle|paramètre|paramètres|programme|mets|met|crée|cree|définis|definis)\s+"
    r"(?:mon\s+)?(?:réveil|reveil|alarme)\s+(?:à|a|pour)\s+"
    r"(?P<hour>\d{1,2})\s*(?::|h)\s*(?P<minute>\d{2})[.!? ]*$",
    re.IGNORECASE,
)
_SETTING_FOLLOWUP = re.compile(
    r"\b(?:active|activer|désactive|desactive|coupe|déconnecte|deconnecte)"
    r"(?:-(?:le|la)|\s+(?:le|la|l['’]))?$",
    re.IGNORECASE,
)
_KNOWN_APP_NAMES = {
    "spotify", "whatsapp", "whats app", "youtube", "youtube music", "chrome",
    "google chrome", "chatgpt", "chat gpt", "instagram", "facebook", "tiktok",
    "gmail", "outlook", "amazon", "google maps", "maps", "discord", "telegram", "messages",
    "google photos", "google photo", "photos",
}
_VOLUME = re.compile(
    r"^(?:mets|règle|regle|baisse|diminue|augmente|monte|laisse)(?:-le)?\s+"
    r"(?:(?:le|la)\s+)?(?:volume|son)?\s*(?:à|a|sur|de)\s*"
    r"(?P<value>\d{1,3})\s*%?[.!? ]*$",
    re.IGNORECASE,
)
_MUTE = re.compile(r"^(?:coupe|couper|mets|met)\s+(?:le\s+)?son[.!? ]*$", re.IGNORECASE)
_DIAL = re.compile(
    r"^(?:appelle|appeler|appel|téléphone à|telephone a)\s+"
    r"(?P<contact>[^.!?\r\n]{1,60})[.!? ]*$",
    re.IGNORECASE,
)
_PREPARE_MESSAGE = re.compile(
    r"^(?:envoie|envoi|envoies|envoyer|écris|ecris|prépare|prepare)(?:-moi)?\s+"
    r"(?:un\s+|le\s+)?message\s+(?P<body>.+?)\s+(?:à|a|pour)\s+"
    r"(?P<contact>[^.!?\r\n]{1,60}?)"
    r"(?:\s+(?:sur|via)\s+(?P<app>whatsapp|sms))?[.!? ]*$",
    re.IGNORECASE,
)
_PREPARE_MESSAGE_RECIPIENT_FIRST = re.compile(
    r"^(?:envoie|envoi|envoies)\s+(?:ce\s+|le\s+)?message\s+(?:à|a|pour)\s+"
    r"(?P<contact>.+?)\s+(?P<body>(?:coucou|bonjour|salut|hello|bonsoir)\b.+)"
    r"[.!? ]*$",
    re.IGNORECASE,
)
_PREPARE_MESSAGE_SAYS = re.compile(
    r"^(?:sur\s+(?P<app>whatsapp|sms)\s+)?"
    r"(?:envoie|envoi|envoies|écris|ecris|prépare|prepare)\s+"
    r"(?:un\s+|le\s+)?message\s+(?:à|a|pour)\s+"
    r"(?P<contact>.+?)\s+(?:qui\s+dit(?:\s+que)?|disant|avec\s+"
    r"(?:le\s+)?texte(?:\s+suivant)?)\s+(?P<body>.+?)[.!? ]*$",
    re.IGNORECASE,
)
_GENERATE_MESSAGE = re.compile(
    r"^(?:rédige|redige|écris|ecris|compose|prépare|prepare|envoie|envoi|envoies)\s+"
    r"(?P<style>.+\b(?:joli|jolie|mignon|mignonne|romantique|tendre|affectueux|"
    r"affectueuse|d['’]amour)\b.*?)\s+(?:pour|à|a)\s+"
    r"(?P<contact>.+?)(?:\s+et\s+envoie(?:-lui)?|\s+et\s+envoi(?:e)?-lui)?"
    r"[.!? ]*$",
    re.IGNORECASE,
)
_PREPARE_EMAIL = re.compile(
    r"^(?:envoie|envoi|envoies|prépare|prepare|compose|écris|ecris)\s+"
    r"(?:un\s+)?(?:e-?mail|mail|courriel)\s+(?:à|a)\s+"
    r"(?P<email>[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,})\s+"
    r"(?:avec\s+)?(?:comme\s+)?objet\s+(?P<subject>.+?)\s+"
    r"(?:et\s+comme\s+)?message\s+(?P<body>.+?)"
    r"(?:\s+(?:sur|via|dans)\s+(?P<app>outlook|gmail))?[.!? ]*$",
    re.IGNORECASE,
)
_DRAFT_EMAIL = re.compile(
    r"^(?:rédige|redige|écris|ecris|compose|prépare|prepare)\s+"
    r"(?:un\s+)?(?:e-?mail|mail|courriel)\s+(?:à|a)\s+"
    r"(?P<email>[A-Z0-9._%+-]+@[A-Z0-9.-]+\.\s*[A-Z]{2,})\s+"
    r"(?P<instructions>.+?)"
    r"(?:\s+et\s+(?:envoie|envoi|envoies)(?:-le)?\s+(?:sur|via|dans)\s+"
    r"(?:(?:ma|mon)\s+)?(?:messagerie\s+)?(?P<app>outlook|gmail))?"
    r"[.!? ]*$",
    re.IGNORECASE,
)
_APP_SEARCH = re.compile(
    r"^(?:"
    r"(?:(?:ouvre|lance)(?:-moi)?|va\s+sur)\s+"
    r"(?:l'application\s+|l'app\s+)?(?P<start_app>amazon|youtube(?:\s+music)?)"
    r"\s+(?:et|puis|,)\s+(?:(?:dans\s+(?:l'application\s+|l'app\s+)?"
    r"(?:amazon|youtube(?:\s+music)?)\s+)?(?:tu\s+)?"
    r"(?:cherche|recherche|trouve)s?(?:-moi)?\s+(?P<start_query>.+))"
    r"|(?:(?:fais|lance)\s+)?(?:une\s+)?(?:recherche|cherche|trouve)(?:-moi)?\s+"
    r"(?P<query>.+?)\s+(?:dans|sur)\s+(?:l'application\s+|l'app\s+)?"
    r"(?P<search_app>amazon|youtube(?:\s+music)?)"
    r"|(?P<bare_query>.+?)\s+dans\s+(?:l'application\s+|l'app\s+)?"
    r"(?P<bare_app>amazon|youtube(?:\s+music)?))"
    r"[.!? ]*$",
    re.IGNORECASE,
)
_APP_SEARCH_REFERENCE = re.compile(
    r"^(?:cherche|recherche|trouve)(?:-moi)?(?:\s+|[- ])"
    r"(?:le|la|les|ça|ca|cela|celui-là|celle-là)"
    r"\s+(?:sur|dans)\s+(?:l'application\s+|l'app\s+)?"
    r"(?P<app>amazon|youtube(?:\s+music)?)(?:\b.*)?[.!? ]*$",
    re.IGNORECASE,
)
_OPEN_CHAT = re.compile(
    r"^(?:ouvre|lance)(?:-moi| moi)?\s+"
    r"(?:(?P<app>whatsapp)\s+(?:sur|dans)\s+)?(?:la\s+)?"
    r"(?:conversation|discussion|chat)\s+(?:de|avec)\s+"
    r"(?P<contact>[^.!?\r\n]{1,60}?)[.!? ]*$",
    re.IGNORECASE,
)
_LOCK_SCREEN = re.compile(
    r"^(?:verrouille|verrouiller|bloque|lock)\s+"
    r"(?:(?:mon|le|l')\s+)?(?:téléphone|telephone|portable|écran|ecran|phone)"
    r"[.!? ]*$",
    re.IGNORECASE,
)
_PLAY_MUSIC = re.compile(
    r"^(?:(?:lance|joue|mets|reprends|play|start|resume)(?:-moi)?\s+)?"
    r"(?:(?:ma|la|le|une|de la)\s+)?(?:musique|playlist|titre|morceau)"
    r"(?:\s+(?:en cours|actif|active|actuelle))?"
    r"(?:\s+(?:sur\s+)?(?P<app>spotify|youtube\s+music))?[.!? ]*$",
    re.IGNORECASE,
)
_MEDIA_CONTROL = re.compile(
    r"^(?P<verb>coupe|arrête|arrete|mets\s+en\s+pause|met\s+en\s+pause|"
    r"pause|reprends|relance|change(?:\s+de)?)(?:-moi)?\s+"
    r"(?:(?:ma|la|le|de)\s+)?(?:musique|lecture|morceau|titre)"
    r"(?:\s+(?:active|actif|en\s+cours|actuelle))?"
    r"(?:\s+(?:sur|dans)\s+(?P<app>spotify|youtube\s+music))?[.!? ]*$",
    re.IGNORECASE,
)
_MUSIC_WITH_QUERY = re.compile(
    r"^(?:lance|joue|mets|recherche|cherche|trouve)(?:-moi)?\s+"
    r"(?:(?:la|le|une|ma|de la)\s+)?(?:musique|chanson|titre|morceau|playlist)"
    r"\s+(?P<query>.+?)(?:\s+(?:sur\s+)?(?P<app>spotify|youtube\s+music))?[.!? ]*$",
    re.IGNORECASE,
)
_MUSIC_TITLE_ON_APP = re.compile(
    r"^(?:lance|joue|mets|recherche|cherche|trouve)(?:-moi)?\s+"
    r"(?P<query>.+?)\s+(?:sur\s+)?(?P<app>spotify|youtube\s+music)[.!? ]*$",
    re.IGNORECASE,
)
_WEB_SEARCH = re.compile(
    r"^(?:(?:fais|effectue|lance|commence|démarre|demarre)(?:-moi)?\s+)?"
    r"(?:(?:une|la)\s+)?(?:recherche|cherche)\b(?P<body>.*)$",
    re.IGNORECASE,
)
_SYSTEM_SETTING = re.compile(
    r"^(?:ouvre(?:-moi)?|ouvre|va dans|affiche|lance)(?:-moi)?\s+"
    r"(?:les\s+)?(?:paramètres|reglages|réglages)\s+(?:du\s+|de\s+)?"
    r"(?P<setting>wifi|wi-fi|bluetooth|mobile|réseau|reseau|son|luminosité|luminosite|"
    r"applications|batterie|écran|ecran|localisation|gps)[.!? ]*$",
    re.IGNORECASE,
)
_SCAN_BLUETOOTH = re.compile(
    r"^(?:scanne|scanner|recherche|cherche|trouve)(?:-moi)?\s+"
    r"(?:les?\s+)?(?:appareils?\s+)?bluetooth(?:[.!? ]*)$",
    re.IGNORECASE,
)
_SETTING_CHANGE = re.compile(
    r"^(?:active|activer|désactive|desactive|désactiver|desactiver|coupe|"
    r"connecte|déconnecte|deconnecte|déconnecter|deconnecter)\s+"
    r"(?:le\s+|la\s+)?(?P<setting>wifi|wi-fi|bluetooth)[.!? ]*$",
    re.IGNORECASE,
)
_CLOSE_APPS = re.compile(
    r"^(?:ferme|fermer|arrête|arrete|quitte|force(?:r)?\s+l'arrêt\s+de)\s+"
    r"(?:(?:mes|toutes?\s+les|toutes\s+mes|les)\s+)?"
    r"(?:applications|apps|applications ouvertes|apps ouvertes)"
    r"[.!? ]*$",
    re.IGNORECASE,
)
_CLOSE_ONE_APP = re.compile(
    r"^(?:ferme|fermer|arrête|arrete|quitte|force(?:r)?\s+l'arrêt\s+de)\s+"
    r"(?:l'application\s+|l'app\s+)?(?P<app>[\w][\w .+'’-]{0,59})[.!? ]*$",
    re.IGNORECASE,
)
_POWER_ACTION = re.compile(
    r"^(?:éteins|eteins|coupe|arrête|arrete|affiche)\s+"
    r"(?:(?:mon|le|l'|ce)\s+)?(?:téléphone|telephone|portable|phone|écran|ecran)"
    r"(?:[.!? ]*)$",
    re.IGNORECASE,
)
_SCREENSHOT = re.compile(
    r"^(?:prends|prendre|fais|fait|capture|enregistre)(?:-moi)?\s+"
    r"(?:une\s+)?capture\s+d['’]écran[.!? ]*$",
    re.IGNORECASE,
)
_SCREENSHOT_ANALYSIS = re.compile(
    r"\b(?:capture\s+d['’]écran|screenshot)\b.{0,100}"
    r"\b(?:décris|decris|analyse|lis|résume|resume)\b",
    re.IGNORECASE,
)
_CALENDAR_QUERY = re.compile(
    r"\b(?:regarde|consulte|lis|montre|affiche|vérifie|verifie|"
    r"qu['’]est-ce qui est prévu|quoi est prévu|qu['’]est-ce que j['’]ai)\b"
    r".{0,100}\b(?:mon\s+)?(?:planning|agenda|calendrier|rendez-vous|événements?|evenements?)\b"
    r"|\b(?:mon\s+)?(?:planning|agenda|calendrier)\b"
    r".{0,80}\b(?:cette semaine|de la semaine|la semaine prochaine|demain|aujourd['’]hui)\b",
    re.IGNORECASE,
)
_INCOMPLETE_EMAIL_SEND = re.compile(
    r"\b(?:envoie|envoi|envoies|prépare|prepare|compose|écris|ecris)\b"
    r".{0,80}\b(?:e-?mails?|courriels?)\b|"
    r"\b(?:e-?mails?|courriels?)\b.{0,80}"
    r"\b(?:envoie|envoi|envoies|prépare|prepare|compose|écris|ecris)\b",
    re.IGNORECASE,
)
_DEVICE_STORAGE = re.compile(
    r"^(?:(?:donne|affiche|indique|combien)\b.{0,80}\b(?:espace|stockage|mémoire|memoire)\b"
    r"|(?:quel|quelle)\b.{0,80}\b(?:stockage|espace)\b)"
    r".{0,80}\b(?:téléphone|telephone|portable|appareil|mobile)\b[.!? ]*$",
    re.IGNORECASE,
)
_UNSUPPORTED_PERSONAL_DATA = (
    (
        re.compile(
            r"\b(?:dernier|dernière|dernieres?|récents?|reçus?|reçu|"
            r"consulte|consulter|lis|lire|cherche|recherche|supprime|efface)\b"
            r".{0,100}\b(?:mails?|e-?mails?|courriels?|outlook|proton|gmail|messagerie)\b"
            r"|\b(?:mails?|e-?mails?|courriels?|outlook|proton|gmail|messagerie)\b"
            r".{0,100}\b(?:dernier|dernière|récents?|reçus?|lire|consulter|supprime|efface)\b",
            re.IGNORECASE,
        ),
        "Je n’ai pas d’accès autorisé au contenu de vos e-mails. Aucune recherche, lecture ou suppression n’a été effectuée.",
    ),
    (
        re.compile(
            r"\b(?:consulte|consulter|lis|lire|regarde|vérifie|verifie|résume|resume|"
            r"qu['’]est-ce qui est prévu|quoi est prévu|prochain rendez-vous)\b"
            r".{0,100}\b(?:agenda|calendrier|rendez-vous|événements|evenements)\b"
            r"|\b(?:agenda|calendrier|rendez-vous|événements|evenements)\b"
            r".{0,100}\b(?:cette semaine|demain|aujourd['’]hui|prochain|prévu|prevu)\b",
            re.IGNORECASE,
        ),
        "Je n’ai pas d’accès autorisé à votre agenda. Je ne peux pas en lire ni en résumer les événements, et je n’en inventerai pas.",
    ),
    (
        re.compile(
            r"\b(?:regarde|décris|decris|analyse|montre)\b.{0,100}"
            r"\b(?:dernière|derniere|récente|recente|nouvelle)\b.{0,40}"
            r"\b(?:photo|image)\b|\b(?:photo|image)\b.{0,80}\b"
            r"(?:décris|decris|analyse)\b",
            re.IGNORECASE,
        ),
        "JARVIS ne peut pas accéder à votre galerie ni analyser une photo non jointe au chat. Aucune image n’a été consultée.",
    ),
)
_ANDROID_INTENT = re.compile(
    r"\b(?:lance|ouvre|démarre|demarre|mets|met|règle|regle|baisse|augmente|"
    r"appelle|appeler|appel|reprends|passe|pause|joue|play|start|resume|"
    r"verrouille|bloque|lock|envoie|envoi|écris|ecris|cherche|recherche|"
    r"active|désactive|desactive|coupe|déconnecte|deconnecte|ferme|quitte|"
    r"regarde|consulte|lis|montre|affiche|vérifie|verifie)\b",
    re.IGNORECASE,
)


def looks_like_android_intent(message: str) -> bool:
    return bool(_ANDROID_INTENT.search(message) or _CALENDAR_QUERY.search(message))


def parse_simple_android_action(
    message: str, history: list[dict[str, Any]] | None = None
) -> AndroidAction | None:
    text = " ".join(message.strip().split())
    text = re.sub(
        r"^(?:bonjour|bonsoir|salut|coucou)\b\s*"
        r"(?:[\wÀ-ÿ'’-]+\s+)?"
        r"(?=(?:s['’]il te plaît\s+)?(?:ouvre|lance|démarre|demarre|va|mets|"
        r"règle|regle|active|désactive|desactive|coupe|ferme|cherche)\b)",
        "",
        text,
        flags=re.IGNORECASE,
    )
    text = re.sub(r"^(?:jarvis|joris)[, ]+", "", text, flags=re.IGNORECASE)
    text = re.sub(
        r"\s+(?:s['’]il te plaît|s['’]il te plait|svp|stp)[.!? ]*$",
        "",
        text,
        flags=re.IGNORECASE,
    )
    normalized = text.casefold().strip(" .!?")

    if _CALENDAR_QUERY.search(text):
        lowered = text.casefold()
        period = (
            "NEXT_WEEK" if "semaine prochaine" in lowered
            else "TODAY" if "aujourd" in lowered
            else "TOMORROW" if "demain" in lowered
            else "THIS_WEEK" if "semaine" in lowered
            else "NEXT_7_DAYS"
        )
        return AndroidAction("READ_CALENDAR", {"period": period})

    previous_assistant = next(
        (
            item
            for item in reversed(history or [])
            if item.get("role") == "assistant" and isinstance(item.get("content"), str)
        ),
        None,
    )
    if (
        _APP_CHOICE_FOLLOWUP.fullmatch(text)
        and previous_assistant is not None
        and re.search(
            r"plusieurs applications|applications? correspondent|nom affiché",
            previous_assistant["content"],
            re.IGNORECASE,
        )
    ):
        for item in reversed(history or []):
            if item.get("role") != "user" or not isinstance(item.get("content"), str):
                continue
            previous = parse_simple_android_action(item["content"])
            if previous is not None and previous.action in {"OPEN_APP", "SMART_LAUNCH"}:
                return previous

    email_match = _PREPARE_EMAIL.fullmatch(text)
    if email_match:
        return AndroidAction(
            "PREPARE_EMAIL",
            {
                "email_address": email_match.group("email"),
                "subject": email_match.group("subject").strip(" \t\r\n\"'«»"),
                "message": email_match.group("body").strip(" \t\r\n\"'«»"),
                **(
                    {"app": email_match.group("app").casefold()}
                    if email_match.group("app")
                    else {}
                ),
            },
            requires_confirmation=True,
        )

    email_draft = _DRAFT_EMAIL.fullmatch(text)
    if email_draft:
        address = re.sub(r"\s+", "", email_draft.group("email"))
        instructions = email_draft.group("instructions").strip(" \t\r\n\"'«»")
        instructions = re.sub(
            r"^(?:qui\s+)?(?:explique|indique|précise|precise|dit)\s+que\s+",
            "",
            instructions,
            flags=re.IGNORECASE,
        )
        if re.fullmatch(r"[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}", address, re.IGNORECASE):
            return AndroidAction(
                "DRAFT_EMAIL",
                {
                    "email_address": address,
                    "instructions": instructions,
                    "app": (email_draft.group("app") or "").casefold(),
                },
                requires_confirmation=True,
            )

    if _INCOMPLETE_EMAIL_SEND.search(text):
        return AndroidAction(
            "UNSUPPORTED_ACTION",
            {
                "message": "Pour préparer un e-mail, indiquez son adresse, son objet et son texte. JARVIS ne l’enverra jamais sans votre action dans l’application."
            },
        )

    app_reference = _APP_SEARCH_REFERENCE.fullmatch(text)
    if app_reference:
        app = app_reference.group("app").casefold()
        for item in reversed(history or []):
            if item.get("role") != "user" or not isinstance(item.get("content"), str):
                continue
            previous = parse_simple_android_action(item["content"])
            if (
                previous is not None
                and previous.action == "APP_SEARCH"
                and str(previous.parameters.get("app_name", "")).casefold() == app
            ):
                return AndroidAction(
                    "APP_SEARCH",
                    {"app_name": app, "query": previous.parameters["query"]},
                )
        return AndroidAction(
            "UNSUPPORTED_ACTION",
            {"message": "Je n’ai pas retrouvé la recherche précédente. Précisez le titre; aucune recherche n’a été lancée."},
        )

    app_search = _APP_SEARCH.fullmatch(text)
    if app_search:
        app = (
            app_search.group("start_app")
            or app_search.group("search_app")
            or app_search.group("bare_app")
            or ""
        )
        query = (
            app_search.group("start_query")
            or app_search.group("query")
            or app_search.group("bare_query")
            or ""
        )
        query = _clean_app_search_query(query)
        if query:
            return AndroidAction(
                "APP_SEARCH", {"app_name": app.casefold(), "query": query}
            )

    for pattern, response in _UNSUPPORTED_PERSONAL_DATA:
        if pattern.search(text):
            return AndroidAction("UNSUPPORTED_ACTION", {"message": response})

    if _SCREENSHOT_ANALYSIS.search(text):
        return AndroidAction(
            "UNSUPPORTED_ACTION",
            {
                "message": "JARVIS peut demander une capture d’écran à Android, mais ne peut pas récupérer ni analyser cette capture. Aucune capture n’a été lue."
            },
        )

    if _DEVICE_STORAGE.fullmatch(text):
        return AndroidAction("DEVICE_INFO", {"kind": "storage"})

    if _DEVICE_BATTERY.fullmatch(text):
        return AndroidAction("DEVICE_INFO", {"kind": "battery"})

    if _MUTE.fullmatch(text):
        return AndroidAction("SET_VOLUME", {"percent": 0})

    alarm_match = _SET_ALARM.fullmatch(text)
    if alarm_match:
        hour = int(alarm_match.group("hour"))
        minute = int(alarm_match.group("minute"))
        if 0 <= hour <= 23 and 0 <= minute <= 59:
            return AndroidAction(
                "SET_ALARM",
                {"hour": hour, "minute": minute},
                requires_confirmation=True,
            )
        return AndroidAction(
            "UNSUPPORTED_ACTION",
            {"message": "L’heure du réveil doit être comprise entre 00:00 et 23:59. Aucun réveil n’a été créé."},
        )

    parts = re.split(
        r"\s+(?:puis|et ensuite|ensuite|et)\s+",
        text,
        maxsplit=3,
        flags=re.IGNORECASE,
    )
    if len(parts) > 1:
        steps = [parse_simple_android_action(part) for part in parts]
        if (
            len(steps) <= 4
            and all(step is not None and step.action != "UNSUPPORTED_ACTION" for step in steps)
        ):
            valid_steps = [step for step in steps if step is not None]
            for index in range(1, len(valid_steps)):
                previous = valid_steps[index - 1]
                current = valid_steps[index]
                if (
                    previous.action == "OPEN_APP"
                    and current.action in {"PLAY_MUSIC", "MEDIA_CONTROL"}
                    and not current.parameters.get("app")
                ):
                    app_name = str(previous.parameters.get("app_name", "")).casefold()
                    if app_name in {"spotify", "youtube music"}:
                        valid_steps[index] = AndroidAction(
                            current.action,
                            {**current.parameters, "app": app_name},
                            current.requires_confirmation,
                        )
            return AndroidAction(
                "SEQUENCE",
                {
                    "steps": [
                        {"action": step.action, "parameters": step.parameters}
                        for step in valid_steps
                    ]
                },
                requires_confirmation=any(step.requires_confirmation for step in valid_steps),
            )

    match = _GENERATE_MESSAGE.fullmatch(text)
    if match:
        contact = match.group("contact").strip(" .!?")
        style = match.group("style").strip(" .!?")
        if contact and style:
            return AndroidAction(
                "DRAFT_MESSAGE",
                {"contact_name": contact, "style": style},
                requires_confirmation=True,
            )

    match = _PREPARE_MESSAGE_SAYS.fullmatch(text)
    if match:
        contact = match.group("contact").strip(" .!?")
        body = match.group("body").strip(" \t\r\n\"'«»")
        if contact and body:
            return AndroidAction(
                "PREPARE_MESSAGE",
                {
                    "contact_name": contact,
                    "message": body,
                    "app": (match.group("app") or "sms").casefold(),
                },
                requires_confirmation=True,
            )

    match = _PREPARE_MESSAGE.fullmatch(text)
    if match:
        body = match.group("body").strip(" \t\r\n\"'«»")
        contact = match.group("contact").strip(" .!?")
        app = (match.group("app") or "sms").casefold()
        if body and contact:
            return AndroidAction(
                "PREPARE_MESSAGE",
                {"contact_name": contact, "message": body, "app": app},
                requires_confirmation=True,
            )

    match = _PREPARE_MESSAGE_RECIPIENT_FIRST.fullmatch(text)
    if match:
        contact = match.group("contact").strip(" .!?")
        body = match.group("body").strip(" \t\r\n\"'«»")
        if contact and body:
            return AndroidAction(
                "PREPARE_MESSAGE",
                {"contact_name": contact, "message": body, "app": "sms"},
                requires_confirmation=True,
            )

    match = _OPEN_CHAT.fullmatch(text)
    if match:
        return AndroidAction(
            "OPEN_CHAT",
            {
                "contact_name": match.group("contact").strip(" .!?"),
                "app": (match.group("app") or "whatsapp").casefold(),
            },
        )

    if _CLOSE_APPS.fullmatch(text):
        return AndroidAction(
            "UNSUPPORTED_ACTION",
            {"message": "Android n’autorise pas JARVIS à forcer la fermeture d’autres applications."},
        )

    if _SCAN_BLUETOOTH.fullmatch(text):
        return AndroidAction(
            "OPEN_SETTING",
            {"setting": "bluetooth", "operation": "scan"},
        )

    match = _SETTING_CHANGE.fullmatch(text)
    if match:
        operation = "disable" if re.match(
            r"^(?:désactive|desactive|désactiver|desactiver|coupe|déconnecte|deconnecte|déconnecter|deconnecter)\b",
            text,
            re.IGNORECASE,
        ) else "enable"
        setting = match.group("setting").casefold().replace("-", "")
        return AndroidAction(
            "OPEN_SETTING",
            {"setting": setting, "operation": operation},
        )

    if _SETTING_FOLLOWUP.search(text):
        setting = ""
        for item in reversed(history or []):
            if item.get("role") != "user":
                continue
            previous_text = str(item.get("content", ""))
            if re.search(r"\bbluetooth\b", previous_text, re.IGNORECASE):
                setting = "Bluetooth"
                break
            if re.search(r"\bwi[\s-]?fi\b", previous_text, re.IGNORECASE):
                setting = "Wi-Fi"
                break
        if setting:
            return AndroidAction(
                "UNSUPPORTED_ACTION",
                {
                    "message": f"Android interdit à JARVIS de désactiver {setting} directement. "
                    "Aucun changement n’a été effectué; désactivez-le dans les réglages."
                },
            )
        return AndroidAction(
            "UNSUPPORTED_ACTION",
            {
                "message": "Je n’ai pas pu identifier quel réglage désactiver. Aucun changement n’a été effectué."
            },
        )
    if _LOCK_SCREEN.fullmatch(text):
        return AndroidAction("LOCK_SCREEN", {})

    media_match = _MEDIA_CONTROL.fullmatch(text)
    if media_match:
        verb = media_match.group("verb").casefold()
        command = (
            "PAUSE" if verb in {"coupe", "arrête", "arrete", "pause", "mets en pause", "met en pause"}
            else "NEXT" if verb.startswith("change")
            else "PLAY"
        )
        app = (media_match.group("app") or "").casefold()
        return AndroidAction(
            "MEDIA_CONTROL",
            {"command": command, **({"app": app} if app else {})},
        )

    match = _WEB_SEARCH.fullmatch(text)
    if match:
        query = _clean_search_query(match.group("body"))
        if query:
            return AndroidAction("WEB_SEARCH", {"query": query, "engine": "google"})

    if _PLAY_MUSIC.fullmatch(text):
        match = _PLAY_MUSIC.fullmatch(text)
        app = (match.group("app") or "").casefold()
        return AndroidAction(
            "PLAY_MUSIC",
            {"query": "", **({"app": app} if app else {})},
        )

    if _SCREENSHOT.fullmatch(text):
        return AndroidAction("SCREENSHOT", {})

    match = _MUSIC_TITLE_ON_APP.fullmatch(text)
    if match:
        query = _clean_music_query(match.group("query"))
        if query:
            return AndroidAction(
                "PLAY_MUSIC", {"query": query, "app": match.group("app").casefold()}
            )

    match = _MUSIC_WITH_QUERY.fullmatch(text)
    if match:
        query = _clean_music_query(match.group("query"))
        if query:
            app = (match.group("app") or "").casefold()
            return AndroidAction(
                "PLAY_MUSIC",
                {"query": query, **({"app": app} if app else {})},
            )

    match = _POWER_ACTION.fullmatch(text)
    if match:
        return AndroidAction("POWER_DIALOG", {})

    match = _SYSTEM_SETTING.fullmatch(text)
    if match:
        return AndroidAction("OPEN_SETTING", {"setting": match.group("setting").casefold()})

    match = _OPEN_APP.fullmatch(text)
    if match:
        requested = match.group("app").strip(" .!?")
        verb = match.group("verb").casefold()
        normalized = re.sub(
            r"^(?:(?:ma|mon|mes|la|le|les)\s+)+", "", requested.casefold()
        )
        if ("google" in normalized and any(
                word in normalized for word in ("photo", "galerie", "gallery", "image")
        )):
            requested = "Google Photos"
            normalized = "google photos"
        elif any(
            word in normalized for word in ("photo", "galerie", "gallery", "image")
        ):
            requested = "Google Photos"
            normalized = "google photos"
        if verb in {"lance", "démarre", "demarre"} and normalized not in _KNOWN_APP_NAMES:
            return AndroidAction("SMART_LAUNCH", {"target": requested})
        return AndroidAction("OPEN_APP", {"app_name": requested})

    if normalized in _KNOWN_APP_NAMES:
        return AndroidAction("OPEN_APP", {"app_name": text.strip(" .!?")})

    match = _VOLUME.fullmatch(text)
    if match:
        value = int(match.group("value"))
        if value <= 100:
            return AndroidAction("SET_VOLUME", {"percent": value})
        return None

    media_actions = {
        "mets en pause": "PAUSE",
        "met en pause": "PAUSE",
        "pause la musique": "PAUSE",
        "mets la musique en pause": "PAUSE",
        "reprends": "PLAY",
        "reprends la musique": "PLAY",
        "relance la musique": "PLAY",
        "passe au morceau suivant": "NEXT",
        "morceau suivant": "NEXT",
        "musique suivante": "NEXT",
    }
    if normalized in media_actions:
        return AndroidAction("MEDIA_CONTROL", {"command": media_actions[normalized]})

    match = _CLOSE_ONE_APP.fullmatch(text)
    if match:
        return AndroidAction(
            "UNSUPPORTED_ACTION",
            {
                "message": "Android n’autorise pas JARVIS à forcer la fermeture de "
                + match.group("app").strip()
                + ". Fermez-la depuis l’interface Android."
            },
        )

    match = _DIAL.fullmatch(text)
    if match:
        return AndroidAction(
            "DIAL_CONTACT",
            {"contact_name": match.group("contact").strip(" .!?")},
            requires_confirmation=True,
        )
    return None


def _clean_search_query(value: str) -> str:
    query = value.strip()
    query = re.sub(
        r"^(?:(?:sur|dans)\s+)?(?:google(?:\s+chrome)?|chrome)\s+",
        "",
        query,
        flags=re.IGNORECASE,
    )
    query = re.sub(
        r"\s+(?:(?:sur|dans|avec)\s+)?(?:google(?:\s+chrome)?|chrome)$",
        "",
        query,
        flags=re.IGNORECASE,
    )
    query = re.sub(r"^(?:de|d['’]|sur|pour)\s+", "", query, flags=re.IGNORECASE)
    return query.strip(" \t\r\n.,!?")


def _clean_music_query(value: str) -> str:
    query = value.strip()
    query = re.sub(
        r"^(?:(?:la|le|une|ma|de la)\s+)?(?:musique|chanson|titre|morceau|playlist)\s+",
        "",
        query,
        flags=re.IGNORECASE,
    )
    query = re.sub(r"^(?:de|d['’])\s*", "", query, flags=re.IGNORECASE)
    query = re.sub(
        r"\s+(?:sur|dans)\s+(?:mon\s+)?(?:spotify|youtube\s+music|téléphone|telephone|portable)$",
        "",
        query,
        flags=re.IGNORECASE,
    )
    query = re.sub(
        r"\s+(?:sur|avec|dans)\s+(?:spotify|youtube\s+music)$",
        "",
        query,
        flags=re.IGNORECASE,
    )
    return query.strip(" \t\r\n.,!?\"'«»")[:120]


def _clean_app_search_query(value: str) -> str:
    query = value.strip()
    query = re.sub(r"^(?:moi\s+)?", "", query, flags=re.IGNORECASE)
    query = re.sub(
        r"^(?:un|une|le|la)\s+(?:livre|produit|article)\s+"
        r"(?:(?:qui\s+s['’]appelle|intitulé|intitule|nommé|nomme)\s+|"
        r"(?:sur|à\s+propos\s+de|au\s+sujet\s+de)\s+)",
        "",
        query,
        flags=re.IGNORECASE,
    )
    query = re.sub(r"^(?:le|la|les|un|une)\s+", "", query, flags=re.IGNORECASE)
    return query.strip(" \t\r\n.,!?\"'«»")[:120]


def classify_android_action(
    message: str, classifier: Callable[..., str], model: str
) -> AndroidAction | None:
    if not looks_like_android_intent(message):
        return None
    result = classifier(
        [
            {
                "role": "system",
                "content": (
                    "Convertis la demande en JSON avec action et parameters. "
                    "Actions autorisées: OPEN_APP(app_name), SMART_LAUNCH(target), "
                    "SET_VOLUME(percent 0..100), MEDIA_CONTROL(command PAUSE/PLAY/NEXT), "
                    "PLAY_MUSIC(query facultative), DIAL_CONTACT(contact_name), "
                    "PREPARE_MESSAGE(contact_name,message,app sms/whatsapp), "
                    "PREPARE_EMAIL(email_address,subject,message,app outlook/gmail facultative), "
                    "OPEN_CHAT(contact_name,app whatsapp), LOCK_SCREEN, OPEN_SETTING(setting), "
                    "WEB_SEARCH(query), APP_SEARCH(app_name,query) seulement si l'application "
                    "Android installée prend en charge la recherche Android, "
                    "DEVICE_INFO(kind storage/battery), READ_CALENDAR(period THIS_WEEK/NEXT_WEEK/"
                    "TODAY/TOMORROW/NEXT_7_DAYS), "
                    "SCREENSHOT, SET_ALARM(hour,minute), POWER_DIALOG, ou SEQUENCE avec 2 à 4 étapes "
                    "dans steps [{action,parameters}]. N'invente aucun contact, numéro, application "
                    "ou résultat. READ_CALENDAR est autorisé seulement avec la permission Android "
                    "READ_CALENDAR. Les e-mails restent inaccessibles. Un message ou e-mail "
                    "doit toujours être préparé pour confirmation, jamais envoyé. "
                    "Une recherche musicale ouvre ses résultats mais ne prétends pas avoir lancé un titre. "
                    "Pour wifi/bluetooth, OPEN_SETTING ouvre les réglages; ne prétends pas changer l'état. "
                    "Pour une demande de fermeture d'apps, utilise UNSUPPORTED_ACTION avec un message "
                    "expliquant la limite Android. Retourne uniquement du JSON."
                ),
            },
            {"role": "user", "content": message[:1000]},
        ],
        model=model,
        temperature=0,
        stream=False,
        format="json",
    )
    if not isinstance(result, str):
        return None
    try:
        payload = json.loads(result)
    except (ValueError, TypeError):
        return None
    if not isinstance(payload, dict):
        return None

    action_name = payload.get("action")
    if action_name == "SEQUENCE":
        steps = payload.get("steps")
        if not isinstance(steps, list) or not 2 <= len(steps) <= 4:
            return None
        validated = [_validate_model_step(step, message) for step in steps]
        if any(step is None or step.action in {"SEQUENCE", "UNSUPPORTED_ACTION"} for step in validated):
            return None
        actions = [step for step in validated if step is not None]
        return AndroidAction(
            "SEQUENCE",
            {
                "steps": [
                    {"action": step.action, "parameters": step.parameters}
                    for step in actions
                ]
            },
            requires_confirmation=any(step.requires_confirmation for step in actions),
        )
    return _validate_model_step(payload, message)


def _validate_model_step(payload: Any, message: str) -> AndroidAction | None:
    if not isinstance(payload, dict):
        return None
    action = payload.get("action")
    parameters = payload.get("parameters", {})
    if not isinstance(parameters, dict):
        return None
    if action == "OPEN_APP":
        name = parameters.get("app_name")
        if isinstance(name, str) and 0 < len(name.strip()) <= 60:
            return AndroidAction("OPEN_APP", {"app_name": name.strip()})
    elif action == "SMART_LAUNCH":
        target = parameters.get("target")
        if isinstance(target, str) and 0 < len(target.strip()) <= 120:
            return AndroidAction("SMART_LAUNCH", {"target": target.strip()})
    elif action == "PLAY_MUSIC":
        query = parameters.get("query", "")
        app = parameters.get("app", "")
        if (
            isinstance(query, str) and len(query.strip()) <= 120
            and isinstance(app, str) and app.casefold() in {"", "spotify", "youtube music"}
        ):
            return AndroidAction(
                "PLAY_MUSIC",
                {
                    "query": _clean_music_query(query) or _music_query_from_message(message),
                    **({"app": app.casefold()} if app else {}),
                },
            )
    elif action == "SET_VOLUME":
        percent = parameters.get("percent")
        if isinstance(percent, int) and not isinstance(percent, bool) and 0 <= percent <= 100:
            return AndroidAction("SET_VOLUME", {"percent": percent})
    elif action == "MEDIA_CONTROL" and parameters.get("command") in {"PAUSE", "PLAY", "NEXT"}:
        app = parameters.get("app", "")
        if app and app not in {"spotify", "youtube music"}:
            return None
        return AndroidAction(
            "MEDIA_CONTROL",
            {"command": parameters["command"], **({"app": app} if app else {})},
        )
    elif action == "PREPARE_EMAIL":
        email = parameters.get("email_address")
        subject = parameters.get("subject")
        body = parameters.get("message")
        app = parameters.get("app", "")
        if (
            isinstance(email, str)
            and re.fullmatch(r"[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}", email, re.IGNORECASE)
            and isinstance(subject, str) and 0 < len(subject.strip()) <= 160
            and isinstance(body, str) and 0 < len(body.strip()) <= 4000
            and isinstance(app, str) and app.casefold() in {"", "outlook", "gmail"}
        ):
            return AndroidAction(
                "PREPARE_EMAIL",
                {
                    "email_address": email,
                    "subject": subject.strip(),
                    "message": body.strip(),
                    **({"app": app.casefold()} if app else {}),
                },
                requires_confirmation=True,
            )
    elif action == "APP_SEARCH":
        app = parameters.get("app_name")
        query = parameters.get("query")
        if (
            isinstance(app, str)
            and 0 < len(app.strip()) <= 60
            and isinstance(query, str) and 0 < len(query.strip()) <= 120
        ):
            return AndroidAction(
                "APP_SEARCH", {"app_name": app.strip(), "query": query.strip()}
            )
    elif action == "READ_CALENDAR" and parameters.get("period") in {
        "THIS_WEEK", "NEXT_WEEK", "TODAY", "TOMORROW", "NEXT_7_DAYS"
    }:
        return AndroidAction("READ_CALENDAR", {"period": parameters["period"]})
    elif action == "DEVICE_INFO" and parameters.get("kind") in {"storage", "battery"}:
        return AndroidAction("DEVICE_INFO", {"kind": parameters["kind"]})
    elif action == "SCREENSHOT" and not parameters:
        return AndroidAction("SCREENSHOT", {})
    elif action == "SET_ALARM":
        hour = parameters.get("hour")
        minute = parameters.get("minute")
        if (
            isinstance(hour, int) and not isinstance(hour, bool) and 0 <= hour <= 23
            and isinstance(minute, int) and not isinstance(minute, bool) and 0 <= minute <= 59
        ):
            return AndroidAction(
                "SET_ALARM", {"hour": hour, "minute": minute}, requires_confirmation=True
            )
    elif action == "DIAL_CONTACT":
        name = parameters.get("contact_name")
        if isinstance(name, str) and 0 < len(name.strip()) <= 60:
            return AndroidAction(
                "DIAL_CONTACT", {"contact_name": name.strip()}, requires_confirmation=True
            )
    elif action == "PREPARE_MESSAGE":
        contact = parameters.get("contact_name")
        body = parameters.get("message")
        app = parameters.get("app", "sms")
        if (
            isinstance(contact, str) and 0 < len(contact.strip()) <= 60
            and isinstance(body, str) and 0 < len(body.strip()) <= 500
            and isinstance(app, str) and app in {"sms", "whatsapp"}
        ):
            return AndroidAction(
                "PREPARE_MESSAGE",
                {"contact_name": contact.strip(), "message": body.strip(), "app": app},
                requires_confirmation=True,
            )
    elif action == "OPEN_CHAT":
        contact = parameters.get("contact_name")
        app = parameters.get("app", "whatsapp")
        if isinstance(contact, str) and 0 < len(contact.strip()) <= 60 and app == "whatsapp":
            return AndroidAction(
                "OPEN_CHAT", {"contact_name": contact.strip(), "app": app}
            )
    elif action == "LOCK_SCREEN" and not parameters:
        return AndroidAction("LOCK_SCREEN", {})
    elif action == "POWER_DIALOG" and not parameters:
        return AndroidAction("POWER_DIALOG", {})
    elif action == "OPEN_SETTING":
        setting = parameters.get("setting")
        operation = parameters.get("operation", "")
        if (
            isinstance(setting, str) and setting.strip()
            and operation in {"", "enable", "disable", "scan"}
        ):
            return AndroidAction(
                "OPEN_SETTING",
                {"setting": setting.strip().casefold(), "operation": operation},
            )
    elif action == "WEB_SEARCH":
        query = parameters.get("query")
        if isinstance(query, str) and 0 < len(query.strip()) <= 180:
            cleaned = _clean_search_query(query)
            if cleaned:
                return AndroidAction(
                    "WEB_SEARCH", {"query": cleaned, "engine": "google"}
                )
    elif action == "UNSUPPORTED_ACTION":
        reason = parameters.get("message")
        if isinstance(reason, str) and 0 < len(reason.strip()) <= 300:
            return AndroidAction("UNSUPPORTED_ACTION", {"message": reason.strip()})
    return None


def _music_query_from_message(message: str) -> str:
    query = re.sub(
        r"^\s*(?:jarvis[, ]*)?(?:mets|met|lance|joue|recherche|cherche|trouve|play|start)\s+",
        "",
        message,
        flags=re.IGNORECASE,
    )
    query = re.sub(
        r"\s+(?:sur|dans)\s+(?:mon\s+)?(?:téléphone|telephone|portable|spotify|youtube music)\s*$",
        "",
        query,
        flags=re.IGNORECASE,
    )
    return _clean_music_query(query)
