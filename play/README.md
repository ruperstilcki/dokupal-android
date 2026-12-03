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

Google ne dozvoljava da prvi build stigne preko API-ja, pa prvi AAB šalješ ručno:

```bash
export JAVA_HOME=/snap/android-studio/current/jbr
./gradlew bundleRelease -PappVersion=0.8.0
# rezultat: app/build/outputs/bundle/release/app-release.aab
```

Play Console → Testing → **Internal testing** → Create new release → otpremi AAB → Save → Review → **Start rollout**.
Dodaj sebe kao testera (Testers → email lista) da bi aplikaciju instalirao iz Play-a.

## 3. Jednom: automatsko slanje sa GitHub-a

### 3a. Service account (ključ kojim GitHub sme da šalje build-ove)
1. https://console.cloud.google.com → napravi projekat (bilo koje ime).
2. APIs & Services → Library → uključi **Google Play Android Developer API**.
3. IAM & Admin → Service Accounts → Create service account (bez uloga) → Keys → Add key → **JSON**.
   Fajl sačuvaj van projekta (npr. `~/Documents/play-service-account.json`); ne ide u git.
4. Play Console → **Users and permissions** → Invite new users → email service account-a
   (`...@...iam.gserviceaccount.com`) → App permissions → izaberi aplikaciju →
   uključi **Release apps to testing tracks** (i „View app information“). Invite.

### 3b. GitHub repozitorijum i tajne
Napravi **privatni** repozitorijum na GitHub-u, pa iz korena projekta:

```bash
git remote add origin git@github.com:TVOJ_NALOG/IME_REPOA.git
git push -u origin main

# Tajne (gh CLI; isto može ručno u Settings → Secrets and variables → Actions)
base64 -w0 upload-keystore.jks | gh secret set SIGNING_KEYSTORE_BASE64
grep storePassword keystore.properties | cut -d= -f2- | tr -d '\n' | gh secret set SIGNING_STORE_PASSWORD
grep keyPassword keystore.properties | cut -d= -f2- | tr -d '\n' | gh secret set SIGNING_KEY_PASSWORD
printf upload | gh secret set SIGNING_KEY_ALIAS
gh secret set PLAY_SERVICE_ACCOUNT_JSON < ~/Documents/play-service-account.json
```

## 4. Svako sledeće izdanje (kada je sve iznad gotovo)

```bash
# 1) upiši novosti u play/whatsnew/whatsnew-en-US i commit-uj
git commit -am "Release 0.8.1"
# 2) tag sa verzijom pokreće build i slanje na Internal testing
git tag v0.8.1
git push origin main v0.8.1
```

- Verzija dolazi iz taga: `v1.2.3` → versionName `1.2.3`, versionCode `10203`. Svaki novi tag mora da bude veći.
- Tok se prati na GitHub-u, u kartici **Actions** (testovi → potpisan AAB → Play). AAB i R8 mapping ostaju
  sačuvani kao artifact.
- U produkciju puštaš ručno: Play Console → Internal testing → **Promote release** → Closed testing ili Production.
  Tako ništa ne ode korisnicima bez tvoje provere.
- Za lokalni build bez taga verzija se uzima iz `gradle.properties` (`appVersion`).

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

  > DokuFlow is a document reader and editor for PDF, Word, Excel, PowerPoint and OpenDocument files. Its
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
