# Objava na Google Play

Sve za Play je u ovom folderu. Tekstovi za prodavnicu su na engleskom (en-US), a uputstvo je na srpskom.

| Šta | Gde |
|---|---|
| Naziv, kratak i pun opis | `listing/en-US/title.txt`, `short_description.txt`, `full_description.txt` |
| Ikonica 512×512, baner 1024×500, 8 snimaka ekrana 1080×1920 | `listing/en-US/images/` |
| „Šta je novo“ za sledeće izdanje | `whatsnew/whatsnew-en-US` (najviše 500 znakova) |
| Politika privatnosti | `privacy-policy.html` (mora da bude javno dostupna na nekoj adresi) |
| Video za deklaraciju „All files access“ | `declarations/all-files-access-demo.mp4` |
| Primeri dokumenata sa snimaka i skripte | `screenshots/samples/`, `graphics/render.py` |

Grafike se prave ponovo jednom komandom, a ime čitaju iz `strings.xml`:
`python3 play/graphics/render.py`

---

## 1. Jednom: Play Console nalog i aplikacija

1. **Developer nalog** (https://play.google.com/console/signup): jednokratno $25, verifikacija identiteta.
   - **Važno za lične naloge** napravljene posle 13. 11. 2023: pre izlaska u produkciju mora da prođe
     **zatvoreno testiranje sa najmanje 12 testera koji su uključeni 14 dana zaredom**. Testeri mogu biti
     prijatelji i porodica (dovoljna je Google adresa). Planiraj ove dve nedelje unapred.
2. **Create app**:
   - App name: vrednost iz `listing/en-US/title.txt`
   - Default language: English (United States) – en-US
   - App or game: App · Free or paid: **Free**
   - Kategorija (u Store settings): **Productivity**
3. **Play App Signing** ostaje uključen (podrazumevano). Google čuva ključ kojim se aplikacija potpisuje za
   korisnike, a ti potpisuješ samo „upload“ ključem:
   - `upload-keystore.jks` + `keystore.properties` u korenu projekta (nisu u git-u).
   - **Napravi rezervnu kopiju oba fajla** (npr. na USB i u password manager). Ako se izgube, upload ključ može
     da se resetuje preko Play podrške, ali to traje danima.

## 2. Jednom: prvo izdanje ručno

Google ne dozvoljava da prvi build stigne preko API-ja, pa prvi AAB šalješ ručno. Lokalni build ima
`versionCode` 1; GitHub posle šalje veće brojeve (broj commit-a).

```bash
export JAVA_HOME=/snap/android-studio/current/jbr
./gradlew bundleRelease
# rezultat: app/build/outputs/bundle/release/app-release.aab
```

Play Console → Test and release → Testing → **Closed testing** → Closed testing – Alpha → Manage track:
Countries / regions, Testers (email lista, 12+ testera), pa **Create new release** → otpremi AAB → Next → Save →
Publishing overview → **Send changes for review**. „Create new release“ je sivo dok zadaci sa Dashboard-a
(koraci 5 i 6) nisu gotovi. Prvi pregled traje od nekoliko sati do nekoliko dana.

## 3. Jednom: automatsko slanje sa GitHub-a

Kod je na GitHub-u: `ruperstilcki/dokupal-android` (javni repo). Tajne za potpisivanje (`SIGNING_*`) i
promenljiva `PLAY_TRACK=alpha` su postavljene. Fali još ključ kojim GitHub sme da šalje na Play; dok ga nema,
workflow napravi AAB, ali ga ne šalje (žuto upozorenje u Actions).

Service account je isti kao za ostale aplikacije (`github-play-upload@familytreeatlas-play.iam.gserviceaccount.com`),
pa novi ne treba:
1. Play Console → **Users and permissions** → klik na service account → App permissions → **Add app** → DokuPal →
   Apply → **Release apps to testing tracks** → Apply → **Save changes**.
2. JSON ključ tog service account-a u GitHub (Google Cloud → projekat familytreeatlas-play → IAM & Admin →
   Service Accounts → service account → Keys → Add key → JSON, ako stari fajl ne postoji):
   ```bash
   gh secret set PLAY_SERVICE_ACCOUNT_JSON --repo ruperstilcki/dokupal-android < ~/Downloads/kljuc.json
   ```
3. Dok aplikacija nije prošla prvi Google-ov pregled, Play prima samo nacrte („Only releases with status draft may
   be created on draft app“). Tada: `gh variable set PLAY_RELEASE_STATUS --body draft --repo ruperstilcki/dokupal-android`,
   a posle odobrenja `gh variable delete PLAY_RELEASE_STATUS --repo ruperstilcki/dokupal-android`.

Kad je sve podešeno: GitHub › Actions › Release to Google Play › **Run workflow**, da proveriš da sve radi.

## 4. Svako sledeće izdanje

Svaki `git push` na `main` koji menja aplikaciju (`app/`, Gradle fajlovi, `play/whatsnew/`) pokreće
`.github/workflows/play.yml`: testovi → AAB potpisan upload ključem → **Closed testing – Alpha**. Svaka verzija ide
Google-u na pregled (posle prvog odobrenja obično od nekoliko minuta do nekoliko sati), pa je testeri dobijaju kao
običan update sa Play-a.

- `versionCode` je broj commit-a na `main`, pa raste sam. `versionName` je `appVersion` u `gradle.properties`;
  menjaš ga ručno kad hoćeš novu oznaku.
- „Šta je novo“: `play/whatsnew/whatsnew-en-US` (najviše 500 znakova). Promeni tekst pre push-a kad verzija donosi
  nešto novo.
- Tok se prati na GitHub-u, u kartici **Actions**. AAB i R8 mapping ostaju sačuvani kao artifact.
- Druga traka: GitHub promenljiva `PLAY_TRACK` (`internal`, `alpha`, `production`; za produkciju service account
  treba i dozvolu „Release to production…“).
- Publishing overview → **Managed publishing** treba da bude isključen; inače odobrena verzija čeka da je ručno
  objaviš.

## 5. Store listing (Main store listing)

- App name, Short description, Full description: kopiraj iz `listing/en-US/`.
- App icon: `images/icon.png` · Feature graphic: `images/featureGraphic.png`
- Phone screenshots: `images/phoneScreenshots/1_en-US.png` … `8_en-US.png` (tim redom).
- Contact details: email je obavezan (vidljiv je u prodavnici); website nije obavezan.

## 6. App content (odgovori za formulare)

**Privacy policy**: objavi `privacy-policy.html` na javnoj adresi i upiši URL. Pre toga zameni `CONTACT_EMAIL`
svojom adresom za podršku. Opcije:
- poseban mali **javni** GitHub repozitorijum samo sa tim fajlom (preimenuj ga u `index.html`) + GitHub Pages
  (Settings → Pages → Deploy from branch); glavni repo ostaje privatan;
- ili Google Sites stranica sa istim tekstom.

**Ads**: No, my app does not contain ads.

**App access**: All functionality is available without special access.

**Content rating** (upitnik): kategorija *All other app types*; na sva pitanja o nasilju, seksualnom sadržaju,
jeziku, drogama, kockanju i sl. odgovor **No**. Na „Does the app allow users to interact or exchange content?“ odgovor
**No**, jer aplikacija nema chat niti deljenje između korisnika. Deljenje fajla preko Android menija se ne računa.
Očekivani rejting: Everyone / PEGI 3.

**Target audience**: 18 and over. Aplikacija nije pravljena za decu; ovo izbegava dodatna pravila za porodične
aplikacije i ne sprečava nikoga da je instalira.

**News app**: No · **Government app**: No · **Financial features**: My app doesn't provide any financial features ·
**Health**: My app does not have any health features.

**Data safety**:
Aplikacija sama ništa ne šalje (nema dozvolu za internet). Ali ML Kit (skeniranje i OCR) kroz Google Play services šalje
Google-u dijagnostiku, pa to prijavljujemo
([ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure)):
- Does your app collect or share any of the required user data types? **Yes**
- Is all of the user data collected by your app encrypted in transit? **Yes**
- Do you provide a way for users to request that their data is deleted? **No**
- Data types:
  - **App info and performance → Diagnostics** i **Other app performance data**: Collected (not shared),
    not processed ephemerally, required (users can't turn it off), purpose: **Analytics**.
  - **Device or other IDs**: Collected (not shared), not processed ephemerally, required, purpose: **Analytics**.
- Sve ostalo (lokacija, lične informacije, fajlovi i dokumenti, fotografije, kontakti…): **ne** prikuplja se.
  Dokumenti se obrađuju samo na telefonu i nikad ne napuštaju uređaj.

**Permissions declaration – All files access (MANAGE_EXTERNAL_STORAGE)**
- Core functionality: **Document management**.
- Opis (paste):

  > DokuPal is a document reader and editor for PDF, Word, Excel, PowerPoint and OpenDocument files. Its
  > optional Files tab lists every document stored on the device in one place, with search and filters by type, so
  > users can find and open documents regardless of which app downloaded or created them (browsers, email,
  > messengers, scanners). Documents saved by other apps are not visible through MediaStore to our app, and the
  > Storage Access Framework cannot list documents across all folders (Download is excluded from folder access),
  > so a complete document list is only possible with All files access. The permission is requested only when the
  > user opens the Files tab and taps "Allow access"; every other feature works with the system file picker. Files
  > are only read on the device; the app has no internet permission and never uploads files.

- Video: otpremi `declarations/all-files-access-demo.mp4` na YouTube kao **Unlisted** (ili Google Drive sa javnim
  linkom) i upiši link.

## 7. Naplata

Za sada ništa ne menjamo. Aplikacija ide kao **Free**. Kasnije se može dodati jednokratna „Pro“ kupovina
(Google Play Billing). Za to će trebati merchant nalog, nova biblioteka u aplikaciji, ažuriran Data safety
(stavka „Purchase history“) i novi tekst u opisu.
Zapamti: **besplatna aplikacija ne može kasnije da postane plaćena**. Može samo da dobije kupovine u aplikaciji,
a to je i bio plan.
