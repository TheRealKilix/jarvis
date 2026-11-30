import json

from app.android_control import classify_android_action, parse_simple_android_action


def test_simple_phone_actions_are_parsed_without_a_model():
    action = parse_simple_android_action("Lance Spotify")
    assert action.action == "OPEN_APP"
    assert action.parameters == {"app_name": "Spotify"}
    assert action.requires_confirmation is False
    assert parse_simple_android_action("Jarvis, lance Spotify").parameters == {
        "app_name": "Spotify"
    }
    assert parse_simple_android_action("ouvre-moi Chrome").parameters == {
        "app_name": "Chrome"
    }
    assert parse_simple_android_action("lance-moi Google Chrome").parameters == {
        "app_name": "Google Chrome"
    }
    assert parse_simple_android_action("Mets le volume à 50 %").parameters == {
        "percent": 50
    }
    assert parse_simple_android_action("Mets en pause").parameters == {
        "command": "PAUSE"
    }


def test_call_intent_always_requires_confirmation():
    action = parse_simple_android_action("Appelle maman")

    assert action.action == "DIAL_CONTACT"
    assert action.parameters == {"contact_name": "maman"}
    assert action.requires_confirmation is True
    assert parse_simple_android_action("Appel Ma Chérie 💖").parameters == {
        "contact_name": "Ma Chérie 💖"
    }


def test_music_and_lock_commands_are_native_actions():
    assert parse_simple_android_action("la musique").action == "PLAY_MUSIC"
    assert parse_simple_android_action("Lance la musique").action == "PLAY_MUSIC"
    assert parse_simple_android_action("lance ma musique sur Spotify").action == "PLAY_MUSIC"
    assert parse_simple_android_action("lance ma musique sur Spotify").parameters == {
        "query": "",
        "app": "spotify",
    }
    assert parse_simple_android_action("lance le titre actif").parameters == {
        "query": ""
    }
    assert parse_simple_android_action(
        "lance la musique partenaire particulier sur Spotify"
    ).parameters == {"query": "partenaire particulier", "app": "spotify"}
    assert parse_simple_android_action("Verrouille mon téléphone").action == "LOCK_SCREEN"


def test_app_launches_are_not_misrouted_as_web_searches():
    assert parse_simple_android_action("ouvre moi youtube").parameters == {
        "app_name": "youtube"
    }
    assert parse_simple_android_action("lance-moi Spotify").parameters == {
        "app_name": "Spotify"
    }
    assert parse_simple_android_action("ouvre ChatGPT").parameters == {
        "app_name": "ChatGPT"
    }
    assert parse_simple_android_action(
        "fais une recherche Google Chrome sur Jeff Bezos"
    ).parameters == {"query": "Jeff Bezos", "engine": "google"}
    assert parse_simple_android_action(
        "lance une recherche de Jeff Bezos sur Google Chrome"
    ).parameters == {"query": "Jeff Bezos", "engine": "google"}
    assert parse_simple_android_action("ouvre Chat GPT").parameters == {
        "app_name": "Chat GPT"
    }


def test_greeting_gallery_alias_and_app_choice_followup_resolve_naturally():
    request = "bonsoir Joris ouvre-moi ma galerie photos Google s'il te plaît"
    action = parse_simple_android_action(request)
    assert action.action == "OPEN_APP"
    assert action.parameters == {"app_name": "Google Photos"}

    followup = parse_simple_android_action(
        "ouvre celle que tu veux",
        [
            {"role": "user", "content": request},
            {
                "role": "assistant",
                "content": "Plusieurs applications correspondent à la demande.",
            },
        ],
    )
    assert followup.action == "OPEN_APP"
    assert followup.parameters == {"app_name": "Google Photos"}


def test_music_query_and_composite_contact_actions_are_structured():
    assert parse_simple_android_action(
        "lance partenaire particulier sur Spotify"
    ).parameters == {"query": "partenaire particulier", "app": "spotify"}
    assert parse_simple_android_action(
        "lance partenaire particulier"
    ).action == "SMART_LAUNCH"
    chat = parse_simple_android_action(
        "ouvre WhatsApp sur la conversation de ma chérie"
    )
    assert chat.action == "OPEN_CHAT"
    assert chat.parameters == {"contact_name": "ma chérie", "app": "whatsapp"}
    message = parse_simple_android_action(
        "envoie le message coucou à ma chérie"
    )
    assert message.action == "PREPARE_MESSAGE"
    assert message.parameters == {
        "contact_name": "ma chérie",
        "message": "coucou",
        "app": "sms",
    }
    assert message.requires_confirmation is True


def test_email_is_prepared_and_app_specific_search_keeps_its_target():
    email = parse_simple_android_action(
        "envoie un mail à aroyas.angel@outlook.fr avec comme objet coucou et comme message test sur Outlook"
    )
    assert email.action == "PREPARE_EMAIL"
    assert email.parameters == {
        "email_address": "aroyas.angel@outlook.fr",
        "subject": "coucou",
        "message": "test",
        "app": "outlook",
    }
    assert email.requires_confirmation is True

    email_draft = parse_simple_android_action(
        "rédige un mail à Arroyas.andgel@outlook. fr qui explique que je ne pourrais pas être là à la réunion de 10h demain et envoie-le sur ma messagerie Outlook"
    )
    assert email_draft.action == "DRAFT_EMAIL"
    assert email_draft.parameters == {
        "email_address": "Arroyas.andgel@outlook.fr",
        "instructions": "je ne pourrais pas être là à la réunion de 10h demain",
        "app": "outlook",
    }

    draft = parse_simple_android_action(
        "rédige un joli message d'amour pour ma chérie et envoie-lui"
    )
    assert draft.action == "DRAFT_MESSAGE"
    assert draft.parameters == {
        "contact_name": "ma chérie",
        "style": "un joli message d'amour",
    }

    whatsapp_message = parse_simple_android_action(
        "sur WhatsApp envoie un message à ma chérie qui dit que je l'aime très fort et qu'elle me manque"
    )
    assert whatsapp_message.action == "PREPARE_MESSAGE"
    assert whatsapp_message.parameters == {
        "contact_name": "ma chérie",
        "message": "je l'aime très fort et qu'elle me manque",
        "app": "whatsapp",
    }

    amazon = parse_simple_android_action(
        "ouvre-moi l'application Amazon et cherche-moi un livre qui s'appelle courir"
    )
    assert amazon.action == "APP_SEARCH"
    assert amazon.parameters == {"app_name": "amazon", "query": "courir"}

    youtube = parse_simple_android_action("ouvre YouTube et dans YouTube tu cherches Fuze III")
    assert youtube.action == "APP_SEARCH"
    assert youtube.parameters == {"app_name": "youtube", "query": "Fuze III"}

    previous_search = parse_simple_android_action(
        "ouvre YouTube et cherche Fuze III"
    )
    follow_up = parse_simple_android_action(
        "cherche-le dans YouTube",
        [{"role": "user", "content": "ouvre YouTube et cherche Fuze III"}],
    )
    assert previous_search.parameters == follow_up.parameters == {
        "app_name": "youtube",
        "query": "Fuze III",
    }


def test_battery_and_mute_requests_are_native_device_actions():
    assert parse_simple_android_action("donne-moi le pourcentage de ma batterie").parameters == {
        "kind": "battery"
    }
    assert parse_simple_android_action("coupe le son").parameters == {"percent": 0}
    assert parse_simple_android_action("baisse-le à 50 %").parameters == {"percent": 50}
    assert parse_simple_android_action("laisse-le à 10 %").parameters == {"percent": 10}


def test_personal_data_requests_fail_closed_instead_of_reaching_chat_model():
    for phrase in (
        "le dernier message Outlook",
        "supprime le message Proton que je viens de recevoir",
        "envoie un email",
        "ouvre mes photos, regarde la dernière image et décris-la",
    ):
        action = parse_simple_android_action(phrase)
        assert action.action == "UNSUPPORTED_ACTION"
        assert action.parameters["message"].startswith(
            ("Je n’ai pas", "JARVIS ne peut pas", "Pour préparer")
        )


def test_screenshot_storage_alarm_and_media_commands_are_explicit():
    assert parse_simple_android_action("prends une capture d'écran").action == "SCREENSHOT"
    assert parse_simple_android_action(
        "donne-moi l'espace de stockage de mon téléphone"
    ).parameters == {"kind": "storage"}
    alarm = parse_simple_android_action("paramètres mon réveil à 6h50")
    assert alarm.action == "SET_ALARM"
    assert alarm.parameters == {"hour": 6, "minute": 50}
    assert alarm.requires_confirmation is True
    assert parse_simple_android_action("Spotify").parameters == {"app_name": "Spotify"}
    assert parse_simple_android_action("ouvre ma boîte mail").parameters == {
        "app_name": "ma boîte mail"
    }
    assert parse_simple_android_action("ouvre mon réveil").parameters == {
        "app_name": "mon réveil"
    }
    assert parse_simple_android_action("ouvre mes photos").parameters == {
        "app_name": "Google Photos"
    }
    assert parse_simple_android_action("lance la playlist chill sur Spotify").parameters == {
        "query": "chill",
        "app": "spotify",
    }
    assert parse_simple_android_action(
        "coupe ma musique active sur Spotify"
    ).parameters == {"command": "PAUSE", "app": "spotify"}
    assert parse_simple_android_action(
        "change de musique sur Spotify"
    ).parameters == {"command": "NEXT", "app": "spotify"}


def test_android_restrictions_and_simple_action_sequences_are_explicit():
    wifi = parse_simple_android_action("désactive le wifi")
    assert wifi.action == "OPEN_SETTING"
    assert wifi.parameters == {"setting": "wifi", "operation": "disable"}
    bluetooth = parse_simple_android_action("désactive le Bluetooth")
    assert bluetooth.action == "OPEN_SETTING"
    assert bluetooth.parameters == {"setting": "bluetooth", "operation": "disable"}
    bluetooth_follow_up = parse_simple_android_action(
        "il n'a pas été désactivé désactive le",
        [
            {"role": "user", "content": "désactive le Bluetooth"},
            {"role": "assistant", "content": "Réglages bluetooth ouvert."},
        ],
    )
    assert bluetooth_follow_up.action == "UNSUPPORTED_ACTION"
    assert "Aucun changement n’a été effectué" in bluetooth_follow_up.parameters["message"]
    close = parse_simple_android_action("ferme toutes mes applications")
    assert close.action == "UNSUPPORTED_ACTION"
    assert parse_simple_android_action("ferme Spotify").action == "UNSUPPORTED_ACTION"
    sequence = parse_simple_android_action("lance Spotify puis mets en pause")
    assert sequence.action == "SEQUENCE"
    assert sequence.parameters["steps"] == [
        {"action": "OPEN_APP", "parameters": {"app_name": "Spotify"}},
        {
            "action": "MEDIA_CONTROL",
            "parameters": {"command": "PAUSE", "app": "spotify"},
        },
    ]


def test_calendar_read_is_routed_and_compound_spotify_play_targets_spotify():
    calendar = parse_simple_android_action("regarde mon planning de la semaine")
    assert calendar.action == "READ_CALENDAR"
    assert calendar.parameters == {"period": "THIS_WEEK"}

    sequence = parse_simple_android_action("ouvre Spotify et lance ma musique")
    assert sequence.action == "SEQUENCE"
    assert sequence.parameters["steps"] == [
        {"action": "OPEN_APP", "parameters": {"app_name": "Spotify"}},
        {
            "action": "PLAY_MUSIC",
            "parameters": {"query": "", "app": "spotify"},
        },
    ]


def test_volume_out_of_range_is_not_routed_as_an_action():
    assert parse_simple_android_action("Mets le volume à 150 %") is None


def test_gemma_intent_output_is_validated_against_allowlist():
    captured = {}

    def classifier(messages, **kwargs):
        captured.update(kwargs)
        return json.dumps(
            {"action": "OPEN_APP", "parameters": {"app_name": "YouTube Music"}}
        )

    action = classify_android_action(
        "Ouvre YouTube Music sur mon téléphone", classifier, "gemma3:4b"
    )

    assert action.action == "OPEN_APP"
    assert action.parameters == {"app_name": "YouTube Music"}
    assert captured == {
        "model": "gemma3:4b",
        "temperature": 0,
        "stream": False,
        "format": "json",
    }


def test_gemma_can_search_other_apps_only_through_android_search_intents():
    action = classify_android_action(
        "Cherche un film dans l’application VLC",
        lambda *args, **kwargs: (
            '{"action":"APP_SEARCH","parameters":'
            '{"app_name":"VLC","query":"un film"}}'
        ),
        "gemma3:4b",
    )

    assert action.action == "APP_SEARCH"
    assert action.parameters == {"app_name": "VLC", "query": "un film"}


def test_gemma_rejects_invalid_generic_app_search_parameters():
    for parameters in (
        {"app_name": "VLC", "query": ""},
        {"app_name": "V" * 61, "query": "un film"},
    ):
        action = classify_android_action(
            "Cherche un film dans une application",
            lambda *args, **kwargs: json.dumps(
                {"action": "APP_SEARCH", "parameters": parameters}
            ),
            "gemma3:4b",
        )
        assert action is None


def test_gemma_cannot_return_unapproved_actions_or_invalid_volume():
    for payload in (
        {"action": "SEND_SMS", "parameters": {"message": "hello"}},
        {"action": "SET_VOLUME", "parameters": {"percent": 500}},
        {"action": "LOCK_SCREEN", "parameters": {"arbitrary": True}},
    ):
        action = classify_android_action(
            "Fais une action sur mon téléphone",
            lambda *args, **kwargs: json.dumps(payload),
            "gemma3:4b",
        )
        assert action is None


def test_gemma_play_music_without_parameters_uses_the_users_search_terms():
    action = classify_android_action(
        "Mets une musique calme sur Spotify sur mon téléphone",
        lambda *args, **kwargs: '{"action":"PLAY_MUSIC"}',
        "gemma3:4b",
    )

    assert action.action == "PLAY_MUSIC"
    assert action.parameters == {"query": "calme"}


def test_gemma_sequence_is_validated_step_by_step():
    action = classify_android_action(
        "Ouvre Spotify puis règle le volume à 30 %",
        lambda *args, **kwargs: json.dumps(
            {
                "action": "SEQUENCE",
                "steps": [
                    {"action": "OPEN_APP", "parameters": {"app_name": "Spotify"}},
                    {"action": "SET_VOLUME", "parameters": {"percent": 30}},
                ],
            }
        ),
        "gemma3:4b",
    )
    assert action.action == "SEQUENCE"
    assert len(action.parameters["steps"]) == 2
    unsafe = classify_android_action(
        "Ouvre Spotify puis fais quelque chose",
        lambda *args, **kwargs: json.dumps(
            {
                "action": "SEQUENCE",
                "steps": [
                    {"action": "OPEN_APP", "parameters": {"app_name": "Spotify"}},
                    {"action": "RUN_SHELL", "parameters": {"command": "whoami"}},
                ],
            }
        ),
        "gemma3:4b",
    )
    assert unsafe is None
