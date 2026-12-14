# My Music

ແອັບ Android ສຳລັບເບິ່ງວິດີໂອ ແລະ ຟັງເພງຈາກ YouTube, ໃຊ້ງານຄ້າຍກັບແອັບ YouTube. ມີຄວາມສາມາດເພີ່ມເຕີມ:

- **ຫຼິ້ນຕໍ່ຕອນປິດຈໍ / ອອກຈາກແອັບ**: ສຽງຫຼິ້ນຕໍ່, ຄວບຄຸມໄດ້ຈາກ notification. ຕອນປິດຈໍ ແອັບຈະຢຸດໂຫຼດພາບເພື່ອປະຢັດເນັດ
- **ດາວໂຫຼດ**: ສຽງຢ່າງດຽວ (M4A) ຫຼື ວິດີໂອ 144p–1080p (MP4). ເບິ່ງ/ຟັງໄດ້ໂດຍບໍ່ຕ້ອງໃຊ້ເນັດ ແລະ ບັນທຶກລົງໂທລະສັບໄດ້ (Movies/MyMusic, Music/MyMusic)
- **EQ 10 ແບນ ແບບລວງຕັ້ງ** (31 Hz–16 kHz, ±12 dB, ມີ limiter ກັນສຽງແຕກ), ຮູບແບບສຽງ 10 ແບບ (ລວມ ໝໍລຳ/ລູກທົ່ງ), ເບດ, ສຽງ 3D
- **ປັບຄີເພງ** ±12 ເຄິ່ງສຽງ ໂດຍຄວາມໄວບໍ່ປ່ຽນ (ປຸ່ມ "ຄີ" ໃນໜ້າເບິ່ງວິດີໂອ)
- **ເຊື່ອງເພງ AI**: ກວດປ້າຍ "Made with AI" ຂອງ YouTube (ເປີດໜ້າວິດີໂອ 1 ອັນຕໍ່ຊ່ອງຢູ່ເບື້ອງຫຼັງ, ຈື່ຊ່ອງ AI ໄວ້), ກວດຄຳໃນຊື່/ຄຳອະທິບາຍ (AI, Suno, ເອໄອ…), ກົດຄ້າງທີ່ວິດີໂອເພື່ອເຊື່ອງ ຫຼື ບລັອກຊ່ອງ
- **ປັດລົງເພື່ອຫຍໍ້**: ປັດວິດີໂອລົງ (ຫຼື ກົດກັບຄືນ) ແລ້ວມັນຈະກາຍເປັນຕົວຫຼິ້ນນ້ອຍລຸ່ມຈໍ, ເພງຫຼິ້ນຕໍ່
- **Android Auto (ຟັງເພງໃນລົດ)**: ເລືອກເພງຈາກ ເພງລາວ / ເພງມາແຮງ / ໝໍລຳ / ດາວໂຫຼດ ໃນໜ້າຈໍລົດ, ສັ່ງດ້ວຍສຽງໄດ້. ໃນລົດດຶງແຕ່ສຽງ (Android Auto ບໍ່ອະນຸຍາດວິດີໂອ). ເທື່ອທຳອິດ: Android Auto → ຕັ້ງຄ່າ → ກົດ "Version" 10 ເທື່ອ → ⋮ → Developer settings → ເປີດ "Unknown sources"
- **ໂໝດແທັບເລັດ**: ໜ້າຫຼັກເປັນຕາຕະລາງ 2-4 ຖັນ, ໜ້າເບິ່ງວິດີໂອມີລາຍການຖັດໄປຢູ່ຖັນຂວາ
- **ອັບເດດອັດຕະໂນມັດ** ເມື່ອ YouTube ປ່ຽນລະບົບ (ເບິ່ງລຸ່ມນີ້)
- ຕົວຫຼິ້ນແບບ YouTube: ແຕະສອງເທື່ອເພື່ອຂ້າມ ±10 ວິ, ເຕັມຈໍແນວນອນ, ຈໍນ້ອຍລອຍ (PiP), ປ່ຽນຄວາມໄວ, ເລືອກຄຸນນະພາບ, ຫຼິ້ນວິດີໂອຕໍ່ໄປອັດຕະໂນມັດ, ຄຳບັນຍາຍ (ຖ້າມີ)
- ໜ້າຫຼັກມີໝວດ, ຊອກຫາພ້ອມຄຳແນະນຳ, ຕົວກັ່ນ ວິດີໂອ/ເພງ, ໂຫຼດເພີ່ມເມື່ອເລື່ອນລົງ

ໄຟລ໌ຕິດຕັ້ງ: `app/build/outputs/apk/debug/app-debug.apk`
ແອັບເກົ່າທີ່ໃຊ້ບໍ່ໄດ້ແລ້ວ: `old/MyMusic-old-4.2.apk`

## ອັບເດດອັດຕະໂນມັດ

ເມື່ອ YouTube ປ່ຽນລະບົບ ແອັບຈະຂຶ້ນ "Could not get any stream". ລະບົບນີ້ແກ້ໃຫ້ເອງ:

1. `.github/workflows/build.yml` ແລ່ນທຸກມື້ເທິງ GitHub: ຖ້າ NewPipeExtractor ອອກເວີຊັນໃໝ່, ມັນຈະປ່ຽນ `extractorVersion` ໃນ `gradle.properties`, build APK ແລ້ວອອກ release `build-<ເລກ>`
2. ແອັບກວດ release ທຸກ 6 ຊົ່ວໂມງ ແລະ ທັນທີທີ່ຫຼິ້ນບໍ່ໄດ້ → ຂຶ້ນໜ້າຕ່າງ "ມີເວີຊັນໃໝ່" → ກົດ ອັບເດດ → Android ຖາມ "ຕິດຕັ້ງ" (ກົດເທື່ອດຽວ; Android ບໍ່ອະນຸຍາດໃຫ້ແອັບຕິດຕັ້ງເອງແບບງຽບໆ)

ກະແຈເຊັນແອັບຢູ່ `keystore/` (**ຢ່າເຮັດເສຍ, ຢ່າ upload**). ຖ້າເສຍກະແຈ, ອັບເດດຈະຕິດຕັ້ງທັບບໍ່ໄດ້ ຕ້ອງລຶບແອັບແລ້ວຕິດຕັ້ງໃໝ່.
Secrets ທີ່ GitHub ຕ້ອງການ: `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_PASSWORD` (ຄ່າຢູ່ໃນ `keystore/keystore.properties`).

## ແກ້ດ້ວຍມື (ຖ້າບໍ່ໃຊ້ GitHub)

1. ເບິ່ງເວີຊັນລ່າສຸດຂອງ NewPipeExtractor: https://github.com/TeamNewPipe/NewPipeExtractor/releases
2. ແກ້ `extractorVersion=` ໃນ `gradle.properties`
3. Build ໃໝ່ (ເບິ່ງລຸ່ມນີ້) ແລ້ວຕິດຕັ້ງ APK ໃໝ່ທັບອັນເກົ່າ

## Build

```powershell
$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat assembleDebug
```

ຖ້າເຫັນ error `Unable to establish loopback connection`, ໃຫ້ຕັ້ງຄ່ານີ້ກ່ອນ ແລ້ວ build ໃໝ່:

```powershell
$env:JAVA_TOOL_OPTIONS="-Djdk.net.unixdomain.tmpdir=$env:USERPROFILE\.gradle\uds -Djava.io.tmpdir=$env:USERPROFILE\.gradle\uds"
```

## ໂຄງສ້າງໂຄດ (`app/src/main/java/la/mymusic/app`)

| ໄຟລ໌ | ໜ້າທີ່ |
|---|---|
| `YtRepository.kt` | ໜ້າຫຼັກ, ຊອກຫາ, ລາຍລະອຽດວິດີໂອ, ເລືອກລິ້ງພາບ/ສຽງ |
| `PlaybackService.kt` | ຫຼິ້ນຢູ່ເບື້ອງຫຼັງ, notification, ຫຼິ້ນຕໍ່ອັດຕະໂນມັດ, ລອງໃໝ່ເມື່ອລິ້ງໝົດອາຍຸ |
| `YtMediaSourceFactory.kt` | ລວມພາບ + ສຽງ ທີ່ YouTube ແຍກໄຟລ໌ໃຫ້ຫຼິ້ນພ້ອມກັນ |
| `YoutubeDataSource.kt`, `YtHttp.kt` | ດຶງຂໍ້ມູນເປັນທ່ອນໆ ແບບທີ່ YouTube ຕ້ອງການ (ກັນ error 403) |
| `DownloadService.kt`, `Mp4Mux.kt`, `DownloadStore.kt` | ດາວໂຫຼດ ແລະ ລວມໄຟລ໌ເປັນ MP4/M4A |
| `AudioEffects.kt`, `EqSheet.kt`, `EqBandsView.kt` | EQ 10 ແບນ, ເບດ, 3D |
| `ContentFilter.kt` | ເຊື່ອງ AI ແລະ ຊ່ອງທີ່ບລັອກ |
| `CarLibrary.kt` | ລາຍການເພງສຳລັບ Android Auto |
| `AiScanner.kt` | ກວດປ້າຍ "Made with AI" ຂອງ YouTube ແລະ ຈື່ຊ່ອງ AI |
| `Updater.kt` | ກວດ ແລະ ຕິດຕັ້ງອັບເດດຈາກ GitHub Releases |
| `MainActivity.kt`, `HomeFragment.kt`, `SearchFragment.kt`, `LibraryFragment.kt` | ໜ້າຫຼັກ, ຊອກຫາ, ດາວໂຫຼດ, ຕົວຫຼິ້ນນ້ອຍ |
| `WatchActivity.kt` | ໜ້າເບິ່ງວິດີໂອ (ຕົວຫຼິ້ນ, ເຕັມຈໍ, PiP, ວິດີໂອຕໍ່ໄປ) |
