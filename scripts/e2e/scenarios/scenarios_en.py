"""Englische Testszenarien (Besprechungssprache Englisch): Dialoge, Erwartungen für den Emulator-Test
(scripts/e2e/check.py) und Goldstandard für die Host-Bewertung (scripts/quality/score.py).

Stimmen (Piper, sherpa-onnx, Archiv vits-piper-<name>): Männer R=ryan, L=alan (britisch), J=joe;
Frauen A=amy, K=kathleen, N=jenny_dioco (britisch). Besprechungsdatum der Host-Bewertung: Montag, 23.11.2026.
Audio: python make_audio.py <voices_dir> <out_dir> --en
"""

VOICES_EN = {"R": "en_US-ryan-low", "L": "en_GB-alan-low", "J": "en_US-joe-medium",
             "A": "en_US-amy-low", "K": "en_US-kathleen-low", "N": "en_GB-jenny_dioco-medium"}

SCENARIOS_EN = {
    # ------------------------------------------------------------------ 2 Personen
    "en_two_people": dict(
        template="DIENSTBESPRECHUNG", language="en",
        lines=[
            ("R", "Hello Ms Carter, just a quick check on the rota for December."),
            ("A", "Sure. I'm still missing two night shifts in the second week."),
            ("R", "I'll cover those myself. Could you finish the rota and put it up by Wednesday?"),
            ("A", "Yes, it will be up by Wednesday. Also, the Christmas party is on the eighteenth of December in the community hall."),
            ("R", "Great, then please invite everyone by the end of the week. Thank you."),
        ],
        expect=dict(speakers=[2, 2], keywords=["rota", "Christmas"], task_owners=["Carter"], min_tasks=1,
                    decisions_any=[]),
    ),
    # ------------------------------------------------------------------ 3 Personen
    "en_three_people": dict(
        template="ALLGEMEIN", language="en",
        lines=[
            ("R", "Good morning everyone. I'm opening our team meeting. Today we will talk about the office move and the new route planning."),
            ("A", "Morning. About the move: the lease for the new office on High Street is signed. We move in on the first of February."),
            ("L", "That's good. But we still need new furniture, and the phone system has to be moved."),
            ("R", "Right. Ms Becker, could you get three quotes for the furniture by Friday?"),
            ("A", "Yes, I'll do that. I'll have the quotes by Friday."),
            ("R", "Very good. Mr Walker, please take care of the phone system and sort it out with the provider by the end of January."),
            ("L", "Okay, I'll call the provider tomorrow. I have one more point on route planning. The northern routes are too long, we lose almost an hour every day."),
            ("A", "I agree. We could split the north route and use a second car."),
            ("R", "So we agree: from March the north route will be split into two routes. Mr Walker will prepare a draft for this by the next meeting."),
            ("L", "Will do. It is still open whether we need an additional nurse for that."),
            ("R", "We will clarify that at the next meeting on the fifteenth of January. Thank you all, I'm closing the meeting."),
        ],
        expect=dict(speakers=[3, 3], keywords=["move", "route"], task_owners=["Becker", "Walker"], min_tasks=2,
                    decisions_any=["March", "route"]),
    ),
    # ------------------------------------------------------------------ Folgesitzung (Aufgabenabgleich)
    "en_follow_up": dict(
        template="ALLGEMEIN", language="en", after="en_three_people",
        lines=[
            ("R", "Welcome to the follow-up meeting. Let's look at the open tasks first."),
            ("A", "The three quotes for the furniture are in, that's done. The cheapest one is from Hollis Furniture."),
            ("R", "Thanks. Then we order from Hollis. Mr Walker, how is the phone system going?"),
            ("L", "I'm still waiting for the provider to call me back. That's still open."),
            ("R", "Okay, then it stays with you. Ms Becker, please order the furniture by Monday."),
        ],
        expect=dict(speakers=[3, 3], keywords=["quotes", "Hollis"], task_owners=["Becker"], min_tasks=1,
                    decisions_any=["Hollis"], completed_tasks_min=1),
    ),
    # ------------------------------------------------------------------ Verein, Abstimmungen, Tagesordnung
    "en_association": dict(
        template="VEREINSSITZUNG", language="en",
        agenda=["Welcome and formalities", "Summer fair", "Membership fee", "Any other business"],
        lines=[
            ("J", "I welcome everyone to the board meeting of the friends' association. Seven members are present, so we have a quorum. Are there any objections to the agenda? That is not the case."),
            ("N", "On the summer fair: I propose we hold it on the fourteenth of June in the city park. The budget would be two thousand pounds."),
            ("L", "I think two thousand pounds is too much. Fifteen hundred should be enough."),
            ("K", "With fifteen hundred pounds we won't get a stage. I'm in favour of two thousand."),
            ("J", "Then let's vote: summer fair on the fourteenth of June with a budget of two thousand pounds. Who is in favour? Five votes. Who is against? One vote. Abstentions? One. The motion is carried."),
            ("R", "I'll take care of the permit from the council by the end of March."),
            ("J", "Thank you, Mr Shaw. Next item, the membership fee. The treasurer proposes to raise the fee to forty pounds a year."),
            ("N", "I'm against it, it will put off new members."),
            ("J", "Let's vote. Who is in favour of raising it to forty pounds? Two votes. Against? Four. One abstention. The motion is rejected."),
            ("K", "Under any other business: I will write an article for the newsletter by the tenth of January."),
            ("J", "Thank you very much. I close the meeting at eight thirty."),
        ],
        expect=dict(speakers=[3, 5], keywords=["summer fair", "fee"], task_owners=["Shaw"], min_tasks=2,
                    decisions_any=["carried", "rejected"], vote_format=True, agenda_topics=True),
    ),
    # ------------------------------------------------------------------ Fallbesprechung, sensible Daten
    "en_case_review": dict(
        template="FALLBESPRECHUNG", language="en",
        lines=[
            ("A", "Today we are discussing Mr Kruger from twelve Linden Road. Since his fall in October he has been unsteady on his feet."),
            ("R", "His daughter called, her number is oh seven seven zero zero, nine zero zero one two three. She would like a home visit."),
            ("A", "My assessment: he needs a walking frame and probably a higher care level."),
            ("R", "So we agree: Ms Smith will apply for the higher care level by the twentieth of December."),
            ("A", "And Mr Patel will organise the walking frame through the medical supply store, ideally this week."),
            ("R", "Review in four weeks at the next case review."),
        ],
        expect=dict(speakers=[2, 2], keywords=["Kruger", "walking frame"], task_owners=["Smith", "Patel"],
                    min_tasks=2, decisions_any=[], sensitive_any=["Kruger", "Linden"], topic_prefix="Case"),
    ),
    # ------------------------------------------------------------------ Übergabe
    "en_handover": dict(
        template="UEBERGABE", language="en",
        lines=[
            ("K", "Handover from the early shift to the late shift. Mrs Lewis in room three drank very little today, please keep an eye on her fluids."),
            ("N", "Understood. How is Mr Baker doing?"),
            ("K", "Mr Baker had a slight fever this morning, thirty eight point one. The GP is coming at four o'clock."),
            ("N", "Okay, I'll take his temperature again at two o'clock and give the value to the doctor."),
            ("K", "In general: the medication delivery arrives tomorrow morning, please accept it."),
        ],
        expect=dict(speakers=[2, 2], keywords=["Lewis", "fever"], task_owners=[], min_tasks=1, decisions_any=[]),
    ),
    # ------------------------------------------------------------------ Vornamen statt Anrede (typisch Englisch)
    "en_project": dict(
        template="ALLGEMEIN", language="en",
        lines=[
            ("J", "Okay, let's get started. The main topic today is the website relaunch."),
            ("A", "The new design is finished. We are only waiting for the texts from marketing."),
            ("J", "Sarah, can you chase marketing and get the texts by Thursday?"),
            ("A", "Sure, I'll follow up with them today."),
            ("L", "On the technical side, the hosting contract runs out at the end of December. We should switch to the new provider."),
            ("J", "Agreed. We decided to move the hosting to the new provider in December. Tom, please prepare the migration plan by next Friday."),
            ("L", "Will do. I'll also book a test date with the provider."),
            ("J", "Good. The launch date is still open, we will decide that next week."),
        ],
        expect=dict(speakers=[3, 3], keywords=["website", "hosting"], task_owners=["Sarah", "Tom"], min_tasks=2,
                    decisions_any=["hosting", "provider"]),
    ),
}

# Eigene Begriffe (wie in den Einstellungen gepflegt)
VOCABULARY_EN = {"en_two_people": ["Carter"], "en_three_people": ["Becker", "Walker"],
                 "en_follow_up": ["Becker", "Walker", "Hollis"], "en_association": ["Shaw"],
                 "en_case_review": ["Smith", "Patel", "Kruger"], "en_handover": ["Lewis", "Baker"],
                 "en_project": ["Sarah", "Tom"]}

# Teilnehmerliste, wie sie Nutzer vorab eingeben würden
PARTICIPANTS_EN = {"en_two_people": ["Ms Carter"], "en_three_people": ["Ms Becker", "Mr Walker"],
                   "en_follow_up": ["Ms Becker", "Mr Walker"], "en_association": ["Mr Shaw"],
                   "en_case_review": ["Ms Smith", "Mr Patel"], "en_handover": [], "en_project": ["Sarah", "Tom"]}

# Offene Aufgaben aus der Vorsitzung (en_three_people) für en_follow_up
OPEN_TASKS_EN = [
    ("Get three quotes for the furniture", "Ms Becker"),
    ("Sort out the phone system with the provider", "Mr Walker"),
    ("Prepare a draft for splitting the north route", "Mr Walker"),
]

# Goldstandard (Aufbau wie scripts/quality/gold.py; Fristen nach EnglishRules.resolveDate, z. B. "fri, 27 nov 2026")
GOLD_EN = {
    "en_two_people": dict(
        tasks=[
            dict(match=[["rota"]], owner=["carter"], due=["25 nov 2026", "wednesday"]),
            dict(match=[["invit"], ["christmas"]], owner=["carter"], due=["27 nov 2026", "end of the week"]),
            dict(match=[["night shift"], ["cover"]], owner=["@R"], due=[], optional=True),
        ],
        names=["Carter"], not_sensitive=["carter"],
    ),
    "en_three_people": dict(
        tasks=[
            dict(match=[["furniture"], ["quote"]], owner=["becker"], due=["27 nov 2026", "friday"]),
            dict(match=[["phone"]], owner=["walker"], due=["31 jan 2027", "end of january"]),
            dict(match=[["draft"], ["route", "split"]], owner=["walker"], due=["next meeting", "15 jan 2027"]),
            dict(match=[["provider"]], optional=True),
            dict(match=[["nurse"]], optional=True),
        ],
        decisions=[dict(match=[["route", "march"], ["route", "split"]])],
        names=["Becker", "Walker"], not_sensitive=["becker", "walker"],
    ),
    "en_follow_up": dict(
        tasks=[
            dict(match=[["order"]], owner=["becker"], due=["30 nov 2026", "monday"]),
            dict(match=[["phone"], ["provider"], ["call"]], optional=True),
        ],
        decisions=[dict(match=[["hollis"]])],
        completed=["quotes for the furniture"], not_completed=["phone system", "north route"],
        names=["Becker", "Walker", "Hollis"], not_sensitive=["becker", "walker"],
    ),
    "en_association": dict(
        tasks=[
            dict(match=[["permit"], ["council"]], owner=["shaw"], due=["31 mar 2027", "end of march"]),
            dict(match=[["article"], ["newsletter"]], owner=["@K"], due=["10 jan 2027", "tenth of january", "10 january"]),
        ],
        decisions=[
            dict(match=[["summer fair"], ["fair"]], vote=("carried", ["5", "1"])),
            dict(match=[["fee"]], vote=("rejected", ["2", "4"])),
        ],
        structure=["agenda"],
        names=["Shaw"], not_sensitive=["shaw"],
    ),
    "en_case_review": dict(
        tasks=[
            dict(match=[["care level"], ["apply"]], owner=["smith"], due=["20 dec 2026", "twentieth of december", "20 december"]),
            dict(match=[["walking frame"], ["frame"]], owner=["patel"], due=["this week", "27 nov 2026"]),
            dict(match=[["home visit"]], optional=True),
            dict(match=[["review"]], optional=True),
        ],
        structure=["Case"],
        names=["Kruger", "Smith", "Patel"],
        sensitive=[["kruger"], ["linden"], ["0770", "07700", "oh seven seven", "900123", "9001"]],
        not_sensitive=["smith", "patel"],
    ),
    "en_handover": dict(
        tasks=[
            dict(match=[["temperature"], ["fever"]], owner=["@N"], due=["two o'clock", "2", "23 nov 2026", "today"]),
            dict(match=[["medication"], ["delivery"]], owner=["@N", "late shift"], due=["24 nov 2026", "tomorrow"]),
            dict(match=[["fluid"], ["drink"]], owner=["@N", "late shift"], due=[], optional=True),
            dict(match=[["doctor"], ["gp"]], optional=True),
        ],
        names=["Lewis", "Baker"],
        sensitive=[["lewis"], ["baker"]],
    ),
    "en_project": dict(
        tasks=[
            dict(match=[["text"], ["marketing"]], owner=["sarah", "@A"], due=["26 nov 2026", "thursday"]),
            dict(match=[["migration"]], owner=["tom", "@L"], due=["4 dec 2026", "next friday", "27 nov 2026", "friday"]),
            dict(match=[["test date"], ["book"]], optional=True),
            dict(match=[["follow up"]], optional=True),
        ],
        decisions=[dict(match=[["hosting"], ["provider"]])],
        names=["Sarah", "Tom"],
    ),
}

NORMAL_EN = list(SCENARIOS_EN)
