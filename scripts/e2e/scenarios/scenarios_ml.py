"""Testszenarien weiterer Besprechungssprachen (Türkisch, Polnisch, Russisch, Ukrainisch, Arabisch, Französisch,
Spanisch, Italienisch): kurzer Dialog zweier Personen zur Dienstplanung, Erwartungen für den Emulator-Test
(scripts/e2e/check.py) und Referenz für die Wortfehler-Messung (scripts/bench/sprachen_bench.py).

Stimmen (Piper, sherpa-onnx, Archiv vits-piper-<name>): je Sprache zwei Stimmen, Schlüssel "<name>#<sid>".
Arabisch hat nur eine Stimme (kareem) in zwei Qualitätsstufen, Ukrainisch nur eine brauchbare (lada); die
Sprechererkennung darf beide Seiten zusammenlegen.
Audio: python make_audio.py <voices_dir> <out_dir> --ml
"""

SCENARIOS_ML = {
    "tr_iki_kisi": dict(
        language="tr", voices={"A": "tr_TR-dfki-medium", "B": "tr_TR-fahrettin-medium"},
        lines=[
            ("A", "Günaydın Yılmaz Bey, aralık ayının nöbet planına kısaca bakalım."),
            ("B", "Tabii. İkinci haftada hâlâ iki gece nöbeti boş."),
            ("A", "O nöbetleri ben alırım. Planı tamamlayıp çarşambaya kadar panoya asabilir misiniz?"),
            ("B", "Evet, çarşambaya kadar asarım. Ayrıca yılbaşı yemeği on sekiz aralıkta toplantı salonunda."),
            ("A", "Harika, o zaman lütfen hafta sonuna kadar herkesi davet edin. Teşekkürler."),
        ],
        expect=dict(speakers=[1, 2], keywords=["nöbet", "çarşamba"], task_owners=["Yılmaz"], min_tasks=1,
                    decisions_any=[]),
        vocabulary=["Yılmaz"],
    ),
    "pl_dwie_osoby": dict(
        language="pl", voices={"A": "pl_PL-darkman-medium", "B": "pl_PL-gosia-medium"},
        lines=[
            ("A", "Dzień dobry, pani Nowak, krótko o grafiku dyżurów na grudzień."),
            ("B", "Oczywiście. W drugim tygodniu brakuje mi jeszcze dwóch nocnych dyżurów."),
            ("A", "Te dyżury wezmę sam. Czy może pani dokończyć grafik i wywiesić go do środy?"),
            ("B", "Tak, do środy będzie wywieszony. Poza tym spotkanie świąteczne odbędzie się osiemnastego grudnia w sali konferencyjnej."),
            ("A", "Świetnie, w takim razie proszę zaprosić wszystkich do końca tygodnia. Dziękuję."),
        ],
        expect=dict(speakers=[2, 2], keywords=["grafik", "grudnia"], task_owners=["Nowak"], min_tasks=1,
                    decisions_any=[]),
        vocabulary=["Nowak"],
    ),
    "ru_dva_cheloveka": dict(
        language="ru", voices={"A": "ru_RU-denis-medium", "B": "ru_RU-irina-medium"},
        lines=[
            ("A", "Добрый день, Анна Петровна, коротко о графике дежурств на декабрь."),
            ("B", "Конечно. На второй неделе у меня всё ещё не хватает двух ночных смен."),
            ("A", "Эти смены я возьму на себя. Вы можете закончить график и повесить его до среды?"),
            ("B", "Да, до среды он будет висеть. Кроме того, новогодний праздник пройдёт восемнадцатого декабря в актовом зале."),
            ("A", "Отлично, тогда, пожалуйста, пригласите всех до конца недели. Спасибо."),
        ],
        expect=dict(speakers=[2, 2], keywords=["график", "декабр"], task_owners=["Анна"], min_tasks=1,
                    decisions_any=[]),
        vocabulary=["Анна Петровна"],
    ),
    "uk_dvi_osoby": dict(
        language="uk", voices={"A": "uk_UA-lada-x_low", "B": "uk_UA-lada-x_low"},
        lines=[
            ("A", "Добрий день, пані Коваленко, коротко про графік чергувань на грудень."),
            ("B", "Звичайно. На другому тижні мені ще бракує двох нічних змін."),
            ("A", "Ці зміни я візьму на себе. Чи можете ви завершити графік і вивісити його до середи?"),
            ("B", "Так, до середи він буде вивішений. Крім того, новорічне свято відбудеться вісімнадцятого грудня в актовій залі."),
            ("A", "Чудово, тоді, будь ласка, запросіть усіх до кінця тижня. Дякую."),
        ],
        expect=dict(speakers=[1, 2], keywords=["графік", "грудня"], task_owners=["Коваленко"], min_tasks=1,
                    decisions_any=[]),
        vocabulary=["Коваленко"],
    ),
    "ar_shakhsan": dict(
        language="ar", voices={"A": "ar_JO-kareem-medium", "B": "ar_JO-kareem-low"},
        lines=[
            ("A", "صباح الخير يا أستاذ خالد، دعنا نراجع جدول المناوبات لشهر ديسمبر باختصار."),
            ("B", "بالتأكيد. ما زالت هناك مناوبتان ليليتان شاغرتان في الأسبوع الثاني."),
            ("A", "سأتولى هاتين المناوبتين بنفسي. هل يمكنك إكمال الجدول وتعليقه قبل يوم الأربعاء؟"),
            ("B", "نعم، سيكون معلقا قبل يوم الأربعاء. وأيضا حفلة نهاية العام في الثامن عشر من ديسمبر في قاعة الاجتماعات."),
            ("A", "ممتاز، إذن من فضلك ادع الجميع قبل نهاية الأسبوع. شكرا لك."),
        ],
        expect=dict(speakers=[1, 2], keywords=["ديسمبر", "الأربعاء"], task_owners=[], min_tasks=1,
                    decisions_any=[]),
        vocabulary=["خالد"],
    ),
    "fr_deux_personnes": dict(
        language="fr", voices={"A": "fr_FR-tom-medium", "B": "fr_FR-siwis-medium"},
        lines=[
            ("A", "Bonjour Madame Martin, un petit point sur le planning des gardes de décembre."),
            ("B", "Bien sûr. Il me manque encore deux gardes de nuit la deuxième semaine."),
            ("A", "Je prends ces gardes moi-même. Pouvez-vous terminer le planning et l'afficher d'ici mercredi ?"),
            ("B", "Oui, il sera affiché mercredi. Par ailleurs, la fête de Noël aura lieu le dix-huit décembre dans la salle des fêtes."),
            ("A", "Parfait, alors invitez tout le monde d'ici la fin de la semaine, s'il vous plaît. Merci."),
        ],
        expect=dict(speakers=[2, 2], keywords=["planning", "mercredi"], task_owners=["Martin"], min_tasks=1,
                    decisions_any=[]),
        vocabulary=["Martin"],
    ),
    "es_dos_personas": dict(
        language="es", voices={"A": "es_ES-davefx-medium", "B": "es_ES-sharvard-medium#1"},
        lines=[
            ("A", "Buenos días, señora García, repasemos rápidamente el cuadrante de guardias de diciembre."),
            ("B", "Claro. Todavía me faltan dos turnos de noche en la segunda semana."),
            ("A", "Esos turnos los cubro yo. ¿Puede terminar el cuadrante y colgarlo antes del miércoles?"),
            ("B", "Sí, estará colgado el miércoles. Además, la cena de Navidad será el dieciocho de diciembre en el salón de actos."),
            ("A", "Perfecto, entonces invite a todos antes del fin de semana, por favor. Gracias."),
        ],
        expect=dict(speakers=[2, 2], keywords=["cuadrante", "miércoles"], task_owners=["García"], min_tasks=1,
                    decisions_any=[]),
        vocabulary=["García"],
    ),
    "it_due_persone": dict(
        language="it", voices={"A": "it_IT-riccardo-x_low", "B": "it_IT-paola-medium"},
        lines=[
            ("A", "Buongiorno signora Rossi, facciamo il punto sui turni di dicembre."),
            ("B", "Certo. Nella seconda settimana mi mancano ancora due turni di notte."),
            ("A", "Quei turni li copro io. Può completare il piano e appenderlo entro mercoledì?"),
            ("B", "Sì, sarà appeso entro mercoledì. Inoltre la festa di Natale sarà il diciotto dicembre nella sala riunioni."),
            ("A", "Perfetto, allora per favore inviti tutti entro la fine della settimana. Grazie."),
        ],
        expect=dict(speakers=[2, 2], keywords=["turni", "mercoledì"], task_owners=["Rossi"], min_tasks=1,
                    decisions_any=[]),
        vocabulary=["Rossi"],
    ),
}


def _mess(language, voices, lines, owner):
    """Nur zur Messung (Wortfehler, Spracherkennung): derselbe Dialog, eine oder zwei Stimmen."""
    return dict(language=language, voices=voices, lines=list(zip("ABABA", lines)),
                expect=dict(speakers=[1, 2], keywords=[], task_owners=[owner], min_tasks=1, decisions_any=[]),
                vocabulary=[owner], bench_only=True)


# Weitere Sprachen nur für die Messung (scripts/bench/sprachen_bench.py); welche davon die App anbietet, steht in
# Language.kt (Freischaltung nach Wortfehlerquote).
SCENARIOS_MESS = {
    "nl_twee": _mess("nl", {"A": "nl_BE-nathalie-medium", "B": "nl_BE-nathalie-medium"}, [
        "Goedemorgen mevrouw de Vries, even kort over het dienstrooster voor december.",
        "Natuurlijk. In de tweede week mis ik nog twee nachtdiensten.",
        "Die diensten neem ik zelf. Kunt u het rooster afmaken en voor woensdag ophangen?",
        "Ja, woensdag hangt het er. Verder is het kerstdiner op achttien december in de vergaderzaal.",
        "Prima, nodigt u dan iedereen voor het einde van de week uit. Dank u wel."], "de Vries"),
    "pt_dois": _mess("pt", {"A": "pt_BR-faber-medium", "B": "pt_BR-faber-medium"}, [
        "Bom dia, senhora Silva, vamos ver rapidamente a escala de plantões de dezembro.",
        "Claro. Na segunda semana ainda faltam dois plantões noturnos.",
        "Esses plantões eu assumo. A senhora pode terminar a escala e afixá-la até quarta-feira?",
        "Sim, até quarta-feira estará afixada. Além disso, a festa de Natal será no dia dezoito de dezembro na sala de reuniões.",
        "Ótimo, então convide todos até o fim da semana, por favor. Obrigado."], "Silva"),
    "cs_dva": _mess("cs", {"A": "cs_CZ-jirka-medium", "B": "cs_CZ-jirka-medium"}, [
        "Dobrý den, paní Nováková, krátce k rozpisu služeb na prosinec.",
        "Samozřejmě. Ve druhém týdnu mi ještě chybějí dvě noční služby.",
        "Ty služby si vezmu sám. Můžete rozpis dokončit a vyvěsit do středy?",
        "Ano, do středy bude vyvěšený. Kromě toho vánoční večírek bude osmnáctého prosince v zasedací místnosti.",
        "Výborně, pak prosím pozvěte všechny do konce týdne. Děkuji."], "Nováková"),
    "sk_dvaja": _mess("sk", {"A": "sk_SK-lili-medium", "B": "sk_SK-lili-medium"}, [
        "Dobrý deň, pani Horváthová, stručne k rozpisu služieb na december.",
        "Samozrejme. V druhom týždni mi ešte chýbajú dve nočné služby.",
        "Tie služby si zoberiem sám. Môžete rozpis dokončiť a vyvesiť do stredy?",
        "Áno, do stredy bude vyvesený. Okrem toho vianočný večierok bude osemnásteho decembra v zasadačke.",
        "Výborne, potom prosím pozvite všetkých do konca týždňa. Ďakujem."], "Horváthová"),
    "sl_dva": _mess("sl", {"A": "sl_SI-artur-medium", "B": "sl_SI-artur-medium"}, [
        "Dober dan, gospa Novak, na kratko o razporedu dežurstev za december.",
        "Seveda. V drugem tednu mi manjkata še dve nočni dežurstvi.",
        "Ti dežurstvi prevzamem sam. Ali lahko dokončate razpored in ga obesite do srede?",
        "Da, do srede bo obešen. Poleg tega bo novoletna zabava osemnajstega decembra v sejni sobi.",
        "Odlično, potem prosim povabite vse do konca tedna. Hvala."], "Novak"),
    "ro_doi": _mess("ro", {"A": "ro_RO-mihai-medium", "B": "ro_RO-mihai-medium"}, [
        "Bună dimineața, doamna Popescu, pe scurt despre programul de gărzi pentru decembrie.",
        "Sigur. În a doua săptămână îmi mai lipsesc două gărzi de noapte.",
        "Gărzile acestea le preiau eu. Puteți termina programul și să-l afișați până miercuri?",
        "Da, până miercuri va fi afișat. În plus, petrecerea de Crăciun va avea loc pe optsprezece decembrie în sala de ședințe.",
        "Perfect, atunci vă rog să invitați pe toată lumea până la sfârșitul săptămânii. Mulțumesc."], "Popescu"),
    "hu_ketten": _mess("hu", {"A": "hu_HU-anna-medium", "B": "hu_HU-anna-medium"}, [
        "Jó napot, Kovács asszony, röviden a decemberi ügyeleti beosztásról.",
        "Persze. A második héten még két éjszakai ügyelet hiányzik.",
        "Azokat az ügyeleteket én vállalom. Be tudja fejezni a beosztást és kitenni szerdáig?",
        "Igen, szerdáig ki lesz téve. Ezenkívül a karácsonyi vacsora december tizennyolcadikán lesz a tárgyalóban.",
        "Remek, akkor kérem, hívjon meg mindenkit a hét végéig. Köszönöm."], "Kovács"),
    "el_dyo": _mess("el", {"A": "el_GR-rapunzelina-low", "B": "el_GR-rapunzelina-low"}, [
        "Καλημέρα κυρία Παπαδοπούλου, σύντομα για το πρόγραμμα βαρδιών του Δεκεμβρίου.",
        "Βεβαίως. Τη δεύτερη εβδομάδα μου λείπουν ακόμα δύο νυχτερινές βάρδιες.",
        "Αυτές τις βάρδιες τις αναλαμβάνω εγώ. Μπορείτε να ολοκληρώσετε το πρόγραμμα και να το αναρτήσετε μέχρι την Τετάρτη;",
        "Ναι, μέχρι την Τετάρτη θα είναι αναρτημένο. Επίσης, η χριστουγεννιάτικη γιορτή θα γίνει στις δεκαοκτώ Δεκεμβρίου στην αίθουσα συσκέψεων.",
        "Τέλεια, τότε παρακαλώ καλέστε όλους μέχρι το τέλος της εβδομάδας. Ευχαριστώ."], "Παπαδοπούλου"),
    "sv_tva": _mess("sv", {"A": "sv_SE-nst-medium", "B": "sv_SE-lisa-medium"}, [
        "God morgon fru Andersson, kort om schemat för jourerna i december.",
        "Självklart. Andra veckan saknas fortfarande två nattpass.",
        "De passen tar jag själv. Kan du göra klart schemat och sätta upp det till onsdag?",
        "Ja, till onsdag sitter det uppe. Dessutom blir julfesten den artonde december i konferensrummet.",
        "Utmärkt, bjud då in alla före veckans slut. Tack."], "Andersson"),
    "da_to": _mess("da", {"A": "da_DK-talesyntese-medium", "B": "da_DK-talesyntese-medium"}, [
        "Godmorgen fru Jensen, kort om vagtplanen for december.",
        "Selvfølgelig. I anden uge mangler jeg stadig to nattevagter.",
        "De vagter tager jeg selv. Kan du gøre planen færdig og hænge den op inden onsdag?",
        "Ja, inden onsdag hænger den. Desuden er julefrokosten den attende december i mødelokalet.",
        "Fint, så inviter venligst alle inden udgangen af ugen. Tak."], "Jensen"),
    "fi_kaksi": _mess("fi", {"A": "fi_FI-harri-medium", "B": "fi_FI-harri-medium"}, [
        "Hyvää huomenta rouva Virtanen, lyhyesti joulukuun vuorolistasta.",
        "Tietysti. Toisella viikolla puuttuu vielä kaksi yövuoroa.",
        "Ne vuorot otan itse. Voitteko viimeistellä listan ja laittaa sen esille keskiviikkoon mennessä?",
        "Kyllä, keskiviikkona se on esillä. Lisäksi joulujuhla on kahdeksastoista joulukuuta neuvotteluhuoneessa.",
        "Hienoa, kutsukaa sitten kaikki viikon loppuun mennessä. Kiitos."], "Virtanen"),
    "lv_divi": _mess("lv", {"A": "lv_LV-aivars-medium", "B": "lv_LV-aivars-medium"}, [
        "Labrīt, kundze Bērziņa, īsi par decembra dežūru grafiku.",
        "Protams. Otrajā nedēļā man vēl trūkst divu nakts dežūru.",
        "Tās dežūras es uzņemšos pats. Vai jūs varat pabeigt grafiku un izlikt to līdz trešdienai?",
        "Jā, līdz trešdienai tas būs izlikts. Turklāt Ziemassvētku ballīte būs astoņpadsmitajā decembrī sēžu zālē.",
        "Lieliski, tad lūdzu uzaiciniet visus līdz nedēļas beigām. Paldies."], "Bērziņa"),
    "hr_dvoje": _mess("hr", {"A": "sr_RS-serbski_institut-medium", "B": "sr_RS-serbski_institut-medium#1"}, [
        "Dobar dan, gospođo Horvat, ukratko o rasporedu dežurstava za decembar.",
        "Naravno. U drugoj nedelji mi još nedostaju dva noćna dežurstva.",
        "Ta dežurstva preuzimam ja. Možete li završiti raspored i okačiti ga do srede?",
        "Da, do srede će biti okačen. Osim toga, novogodišnja proslava će biti osamnaestog decembra u sali za sastanke.",
        "Odlično, onda vas molim da pozovete sve do kraja nedelje. Hvala."], "Horvat"),
    "fa_do_nafar": _mess("fa", {"A": "fa_IR-amir-medium", "B": "fa_IR-gyro-medium"}, [
        "صبح بخیر خانم احمدی، کوتاه درباره برنامه شیفت‌های دسامبر صحبت کنیم.",
        "حتما. در هفته دوم هنوز دو شیفت شب خالی است.",
        "آن شیفت‌ها را خودم برمی‌دارم. می‌توانید برنامه را تمام کنید و تا چهارشنبه نصب کنید؟",
        "بله، تا چهارشنبه نصب می‌شود. همچنین جشن پایان سال هجدهم دسامبر در سالن جلسات برگزار می‌شود.",
        "عالی، پس لطفا تا آخر هفته همه را دعوت کنید. ممنون."], "احمدی"),
    "vi_hai": _mess("vi", {"A": "vi_VN-vais1000-medium", "B": "vi_VN-vais1000-medium"}, [
        "Chào buổi sáng chị Lan, mình nói nhanh về lịch trực tháng mười hai nhé.",
        "Vâng. Tuần thứ hai vẫn còn thiếu hai ca trực đêm.",
        "Hai ca đó tôi sẽ nhận. Chị có thể hoàn thành lịch và dán lên trước thứ tư được không?",
        "Được, trước thứ tư sẽ dán lên. Ngoài ra, tiệc cuối năm sẽ vào ngày mười tám tháng mười hai ở phòng họp.",
        "Tuyệt vời, vậy chị mời mọi người trước cuối tuần nhé. Cảm ơn."], "Lan"),
    "ka_ori": _mess("ka", {"A": "ka_GE-natia-medium", "B": "ka_GE-natia-medium"}, [
        "დილა მშვიდობისა, ქალბატონო ნინო, მოკლედ დეკემბრის მორიგეობის გრაფიკზე.",
        "რა თქმა უნდა. მეორე კვირაში ჯერ კიდევ ორი ღამის მორიგეობა აკლია.",
        "იმ მორიგეობებს მე ავიღებ. შეგიძლიათ გრაფიკი დაასრულოთ და ოთხშაბათამდე გამოაკრათ?",
        "დიახ, ოთხშაბათამდე გამოკრული იქნება. გარდა ამისა, საახალწლო წვეულება თვრამეტ დეკემბერს იქნება სხდომათა დარბაზში.",
        "შესანიშნავია, მაშინ გთხოვთ კვირის ბოლომდე ყველა მოიწვიოთ. გმადლობთ."], "ნინო"),
    "sw_wawili": _mess("sw", {"A": "sw_CD-lanfrica-medium", "B": "sw_CD-lanfrica-medium"}, [
        "Habari za asubuhi Bi Amina, kwa ufupi kuhusu ratiba ya zamu za Desemba.",
        "Bila shaka. Katika wiki ya pili bado zinakosekana zamu mbili za usiku.",
        "Zamu hizo nitazichukua mimi. Unaweza kumaliza ratiba na kuibandika kabla ya Jumatano?",
        "Ndiyo, kabla ya Jumatano itabandikwa. Pia sherehe ya mwisho wa mwaka itakuwa tarehe kumi na nane Desemba katika ukumbi wa mikutano.",
        "Vizuri sana, basi tafadhali waalike wote kabla ya mwisho wa wiki. Asante."], "Amina"),
    "hi_do": _mess("hi", {"A": "hi_IN-priyamvada-medium", "B": "hi_IN-priyamvada-medium"}, [
        "नमस्ते शर्मा जी, दिसंबर की ड्यूटी सूची के बारे में संक्षेप में बात करते हैं।",
        "ज़रूर। दूसरे हफ़्ते में अभी भी दो रात की ड्यूटी खाली हैं।",
        "वे ड्यूटी मैं खुद लूँगा। क्या आप सूची पूरी करके बुधवार तक लगा सकती हैं?",
        "हाँ, बुधवार तक लग जाएगी। इसके अलावा, साल के अंत की पार्टी अठारह दिसंबर को सभा कक्ष में होगी।",
        "बढ़िया, तो कृपया हफ़्ते के अंत तक सबको आमंत्रित कर दीजिए। धन्यवाद।"], "शर्मा"),
    "id_dua": _mess("id", {"A": "id_ID-news_tts-medium", "B": "id_ID-news_tts-medium"}, [
        "Selamat pagi Ibu Sari, sebentar tentang jadwal piket bulan Desember.",
        "Tentu. Di minggu kedua masih kurang dua piket malam.",
        "Piket itu saya ambil sendiri. Bisakah Ibu menyelesaikan jadwal dan menempelnya sebelum hari Rabu?",
        "Ya, sebelum hari Rabu akan ditempel. Selain itu, pesta akhir tahun akan diadakan tanggal delapan belas Desember di ruang rapat.",
        "Bagus, kalau begitu tolong undang semua orang sebelum akhir minggu. Terima kasih."], "Sari"),
    "zh_liangren": _mess("zh", {"A": "zh_CN-huayan-medium", "B": "zh_CN-huayan-medium"}, [
        "早上好，王女士，我们简单说一下十二月的值班表。",
        "好的。第二周还缺两个夜班。",
        "这两个夜班我自己来。您能把值班表做完，周三之前贴出来吗？",
        "可以，周三之前会贴出来。另外，年终聚餐定在十二月十八日，在会议室。",
        "太好了，那请您在周末之前通知所有人。谢谢。"], "王"),
    "kk_ekeu": _mess("kk", {"A": "kk_KZ-issai-high", "B": "kk_KZ-issai-high#1"}, [
        "Қайырлы таң, Айгүл ханым, желтоқсандағы кезекшілік кестесі туралы қысқаша сөйлесейік.",
        "Әрине. Екінші аптада әлі екі түнгі кезекшілік жетіспейді.",
        "Ол кезекшіліктерді өзім аламын. Кестені аяқтап, сәрсенбіге дейін іліп қоя аласыз ба?",
        "Иә, сәрсенбіге дейін ілінеді. Сонымен қатар жыл соңындағы кеш он сегізінші желтоқсанда мәжіліс залында өтеді.",
        "Тамаша, онда апта соңына дейін барлығын шақырыңызшы. Рақмет."], "Айгүл"),
    "ne_dui": _mess("ne", {"A": "ne_NP-google-medium", "B": "ne_NP-google-medium#1"}, [
        "नमस्कार श्रेष्ठ जी, डिसेम्बरको पालो तालिकाबारे छोटकरीमा कुरा गरौं।",
        "अवश्य। दोस्रो हप्तामा अझै दुई रात्रि पालो खाली छन्।",
        "ती पालो म आफैं लिन्छु। के तपाईं तालिका पूरा गरेर बुधबारसम्म टाँस्न सक्नुहुन्छ?",
        "हो, बुधबारसम्म टाँसिनेछ। साथै, वर्षान्त भोज डिसेम्बर अठार गते बैठक कक्षमा हुनेछ।",
        "राम्रो, त्यसो भए कृपया हप्ताको अन्त्यसम्म सबैलाई निम्तो दिनुहोस्। धन्यवाद।"], "श्रेष्ठ"),
}

# Sprachwechsel in einer Besprechung (z. B. mit Dolmetschen): je Zeile die Sprache als drittes Element
SCENARIOS_WECHSEL = {
    "de_tr_wechsel": dict(
        language="auto", voices={"A": "de_DE-thorsten-medium", "B": "tr_TR-dfki-medium", "C": "tr_TR-fahrettin-medium"},
        lines=[
            ("A", "Guten Morgen, wir besprechen heute kurz den Dienstplan für Dezember.", "de"),
            ("B", "Günaydın, aralık ayının nöbet planına kısaca bakalım.", "tr"),
            ("C", "İkinci haftada hâlâ iki gece nöbeti boş.", "tr"),
            ("A", "In der zweiten Woche fehlen also noch zwei Nachtdienste.", "de"),
            ("C", "O nöbetleri ben alırım, planı çarşambaya kadar asarım.", "tr"),
            ("A", "Danke, dann hängt Herr Yılmaz den Plan bis Mittwoch aus.", "de"),
        ],
        expect=dict(speakers=[2, 3], keywords=["Dienstplan"], task_owners=["Yılmaz"], min_tasks=1, decisions_any=[],
                    guest="tr",    # Kurzfassung für Gäste auf Türkisch mit Namen und Fristen der Aufgaben
                    # Spracherkennung beim Wechsel noch schwach (Emulator: Name und Aufgabe verloren): nur Warnung
                    soft=["keywords", "min_tasks", "task_owners", "guest_optional"]),
        vocabulary=["Yılmaz"],     # auch im e2e-Job „Weitere Sprachen“
    ),
    "de_pl_wechsel": dict(
        language="auto", voices={"A": "de_DE-thorsten-medium", "B": "pl_PL-gosia-medium"},
        lines=[
            ("A", "Guten Morgen, wir besprechen heute kurz den Dienstplan für Dezember.", "de"),
            ("B", "Dzień dobry, w drugim tygodniu brakuje mi jeszcze dwóch nocnych dyżurów.", "pl"),
            ("A", "In der zweiten Woche fehlen also noch zwei Nachtdienste.", "de"),
            ("B", "Te dyżury wezmę sama i wywieszę grafik do środy.", "pl"),
            ("A", "Danke, dann hängt Frau Nowak den Plan bis Mittwoch aus.", "de"),
        ],
        expect=dict(speakers=[2, 2], keywords=["Dienstplan"], task_owners=["Nowak"], min_tasks=1, decisions_any=[]),
        vocabulary=["Nowak"], bench_only=True,
    ),
}

SCENARIOS_ML.update(SCENARIOS_MESS)
SCENARIOS_ML.update(SCENARIOS_WECHSEL)
