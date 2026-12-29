# Google Play: Veröffentlichung

Alles, was die Play Console abfragt, mit fertigen Antworten. Die Store-Texte und Grafiken liegen in `fastlane/metadata/android/` (en-US und de-DE).

## 1. Vorbereitung

- **Entwicklerkonto:** einmalig 25 USD. Neue *private* Konten (nach dem 13.11.2023 angelegt) müssen vor der Freigabe **einen geschlossenen Test mit mindestens 12 Testern über 14 Tage am Stück** machen. Interne und offene Tests zählen dafür nicht.
- **App-Datei:** `health-bridge-play.aab`. Sie hängt nicht am Release, sondern 7 Tage lang am Build-Lauf: Actions → Lauf der Veröffentlichung (Ereignis „release“) → unten unter Artifacts `health-bridge-play`. Herunterladen geht nur angemeldet. Sie ist mit deinem Release-Schlüssel signiert und enthält keinen Ko-fi-Link.
- **App-Signatur:** In der Play Console bei *App-Signatur durch Google Play* die Option **„Eigenen Schlüssel verwenden“** wählen und deinen vorhandenen Release-Schlüssel hochladen (die Console zeigt dafür eine Anleitung mit dem PEPK-Tool). Dann haben die GitHub-APK und die Play-Version dieselbe Signatur und Nutzer können zwischen beiden wechseln, ohne neu zu installieren. Wählst du „von Google erstellen“, geht das nicht.
- **Datenschutzerklärung (URL):** `https://github.com/semagess/health-bridge/blob/main/PRIVACY.md`.

## 2. Store-Eintrag

| Feld | Inhalt |
|---|---|
| App-Name | Health Bridge |
| Kategorie | Gesundheit & Fitness |
| Kurzbeschreibung | `short_description.txt` |
| Vollständige Beschreibung | `full_description.txt` |
| App-Symbol 512 × 512 | `images/icon.png` |
| Vorstellungsgrafik 1024 × 500 | `images/featureGraphic.png` |
| Screenshots Smartphone | `images/phoneScreenshots/` (hell und dunkel). Neue Aufnahmen legt jeder Build auf den Branch `screenshots`. |
| E-Mail-Adresse | deine Kontaktadresse (Pflicht, wird öffentlich angezeigt) |
| Website | https://github.com/semagess/health-bridge |

Kein Ko-fi-Link im Play-Eintrag: Google erlaubt Spendenlinks an Entwickler nur über Google-Play-Abrechnung.

## 3. App-Inhalte (Richtlinie → App-Inhalte)

**Werbung:** Nein, die App enthält keine Werbung.

**App-Zugriff:** Alle Funktionen ohne besonderen Zugriff verfügbar (kein Konto, keine Anmeldung).

**Einstufung (Fragebogen):** Kategorie *Alle anderen App-Typen*. Alle Fragen zu Gewalt, Sexualität, Sprache, Drogen, Glücksspiel: Nein. Nutzer können nicht miteinander kommunizieren, keine Inhalte teilen, keine Standortweitergabe, keine digitalen Käufe.

**Zielgruppe:** 18 Jahre und älter. Nicht für Kinder ansprechend.

**Datensicherheit:**
- Erhebt oder teilt die App Nutzerdaten? → **Nein.** Begründung: Alle Daten bleiben auf dem Gerät. Daten, die nur auf dem Gerät verarbeitet werden, gelten bei Google nicht als „erhoben“. Die App hat keine Internetberechtigung.
- Damit entfallen die Fragen zu Verschlüsselung und Löschung.

**Regierungs-App, Finanzfunktionen, Nachrichten, Gesundheitsbehörden:** jeweils Nein.

**Gesundheits-Apps (Erklärung):**
- Funktionen: *Aktivität und Fitness*, *Ernährung und Gewichtsmanagement*, *Schlafmanagement*. Keine medizinischen Funktionen, kein Medizinprodukt.
- Die Beschreibung enthält den Hinweis, dass die App kein Medizinprodukt ist.

**Health Connect:** Die App fordert nur **Schreib**berechtigungen an, keine Leseberechtigungen. Für jede Berechtigung fragt die Console einen Anwendungsfall und eine Begründung ab. Anwendungsfall jeweils: *Fitness und Wellness* (Gewichts-, Ernährungs- und Vitalwerte ggf. *Gesundheitsmanagement*). Gemeinsamer Begründungstext, auf Englisch:

> Health Bridge is a bridge app. Pebble smartwatch apps and user-created automations (Tasker, MacroDroid, Home Assistant) send entries the user logged, and Health Bridge writes them to Health Connect so the user can see them in Google Health and other apps. The app only writes and never reads. It requests a write permission only after a source the user has approved sends that data type, so most users grant only one or two permissions. Example: the Pebble water tracker AquaCave sends each drink, which is written as a HydrationRecord.

Ein Satz pro Berechtigung, den du dahinter setzen kannst:

| Berechtigung | Zusatz |
|---|---|
| WRITE_HYDRATION | Drinks logged on the watch, for example with AquaCave. |
| WRITE_NUTRITION | Caffeine and food energy logged by the user. |
| WRITE_WEIGHT, WRITE_HEIGHT, WRITE_BODY_FAT | Body measurements entered by the user or sent from a smart scale automation. |
| WRITE_BODY_TEMPERATURE, WRITE_BLOOD_GLUCOSE, WRITE_BLOOD_PRESSURE, WRITE_OXYGEN_SATURATION, WRITE_RESPIRATORY_RATE | Readings the user takes and logs on the watch or through an automation. |
| WRITE_HEART_RATE, WRITE_RESTING_HEART_RATE, WRITE_HEART_RATE_VARIABILITY, WRITE_VO2_MAX | Values measured or calculated by a watchapp. |
| WRITE_STEPS, WRITE_DISTANCE, WRITE_FLOORS_CLIMBED, WRITE_ELEVATION_GAINED, WRITE_ACTIVE_CALORIES_BURNED, WRITE_TOTAL_CALORIES_BURNED, WRITE_WHEELCHAIR_PUSHES | Activity counted by a watchapp or reported by an automation. |
| WRITE_SLEEP | Sleep sessions recorded by a watchapp. |
| WRITE_EXERCISE | Workouts recorded by a watchapp. |

Falls Google die Anzahl der Berechtigungen beanstandet, kann die Play-Version auf die Typen beschränkt werden, die heute wirklich gesendet werden (Wasser zuerst).

## 4. Testen und Freigabe

1. **Interner Test** (optional, sofort): AAB hochladen, dich selbst als Tester eintragen, Installation aus Play prüfen.
2. **Geschlossener Test:** gleiche AAB, Liste mit mindestens 12 Google-Konten, Testlink verschicken. Die Tester müssen 14 Tage am Stück angemeldet bleiben. In dieser Zeit möglichst keine neue Version hochladen.
3. **Zugang zur Produktion beantragen:** Die Console fragt nach dem Test, wie getestet wurde und was sich geändert hat. Konkrete Antworten helfen, zum Beispiel: „Tester haben AquaCave-Getränke und Tasker-Einträge gesendet und in Google Health geprüft.“
4. **Produktion:** Version hochladen, Versionshinweise aus `changelogs/5.txt`.

## 5. Spätere Versionen

Für jede neue Version `versionCode` in `app/build.gradle.kts` erhöhen, auf GitHub veröffentlichen, die neue `health-bridge-play.aab` aus dem Build-Lauf (innerhalb von 7 Tagen) in die Play Console laden und `changelogs/<versionCode>.txt` anlegen.
