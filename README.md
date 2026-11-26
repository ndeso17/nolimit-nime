# NimeNoLimit

Modul **LSPosed** untuk menembus limitasi aplikasi: membuka fitur premium,
menghilangkan batas kuota/tiket, mematikan iklan, dan menekan popup izin
serta notifikasi — **tanpa memodifikasi APK** (signature asli tetap utuh).

> Proyek ini untuk penggunaan pribadi & pembelajaran. Gunakan dengan bijak.

---

## Apa yang dilakukan

Modul ini meng-hook komponen framework di dalam proses aplikasi target:

| Hook | Efek |
|---|---|
| `SharedPreferences` (`getAll`/`getInt`/`getLong`) | Memaksa status premium aktif & kuota tak terbatas |
| `Activity#requestPermissions` | Menjawab permintaan izin tanpa memunculkan dialog |
| `NotificationManager#notify` | Memblokir semua notifikasi |
| Channel plugin iklan (AdMob) | Mematikan seluruh iklan AdMob |
| `UnityAds.show` / `UnityAdsImplementation.show` | Mematikan seluruh iklan Unity Ads |

### Drama ID (`com.stream.newdrakorid`)

Drama ID adalah aplikasi native (Kotlin), bukan Flutter, dan **tidak punya
paket VIP/premium terpisah**: monetisasinya iklan (IronSource/LevelPlay +
Unity Ads + Mintegral + Vungle) dan poin yang divalidasi server. Modul ini
mengaktifkan mode *ads-free* bawaan aplikasi dan melewati blok anti-tamper:

| Hook | Efek |
|---|---|
| `EncryptedPrefs#getBoolean/getInt/getString` | Memaksa `admin_ads_free=true`, `account_role="admin"` (hanya berlaku saat sudah login), semua `ads_*_enable=false`, `root_check_enable`/`integrity_enable`/`installFromStore_enable=false`, `max_download=0` (tanpa batas), dan menghapus banner blokir `offline_block_*` |
| `defpackage.ff#L` + `h`/`G`/`e`/`z`/`f`/`A`/`B`/`E`/`U` | Mengaktifkan `ff.n0` (kill-switch iklan bawaan app) → banner, native, interstitial, rewarded, dan init LevelPlay dilewati |
| `Security#getTamperCode`/`blockIfTampered`/`isDeviceRooted`/`isHooked`/`verifyInstallerId` | Melewati blok root, hook/Xposed, debug, sideload, dan versi termodifikasi |
| `TamperState`, `NativeGuard`, `FridaDetector`, `ProxyTools` | Menetralkan scanner runtime (tetap menjaga `videoAuth` agar playback jalan) |
| `IntegrityGuard` | Mematikan Play Integrity gate |
| `UserSession#isLoggedIn` (hanya saat tap tombol HD di `ActivityStreamPlayer`) | Menonton **HD tanpa login** (gerbang login HD murni di sisi klien) |
| `ActivityStreamPlayer#initVideo` (after) | Kualitas default langsung **HD** bila URL HD tersedia; jika tidak, muncul toast "Stream HD tidak ditemukan, memutar SD" |
| `defpackage.pc#onPlayerError` | HD yang gagal diputar otomatis jatuh ke SD + toast, bukan dialog error (link kedaluwarsa tetap memakai refresh bawaan app) |
| `ActivityStreamPlayer`/`ActivityDetailNew#onCreate` (after) | Bila `str_url_hd` berisi URL HD, memaksa `is_hd_available=true` dan menampilkan kembali tombol kualitas yang disembunyikan untuk tamu |
| `ActivityStreamPlayer#lambda$onCreate$1` | Tetap di SD bila episode tidak punya URL HD (mencegah crash) |
| `MainActivity#askNotificationPermission`, `NotifPrompt#shouldShow/enable/onResult` | Menghapus dialog izin notifikasi dan kartu "Nyalakan notifikasi" |

> Drama ID tidak menyediakan "VIP" di sisi klien. Status admin/poin yang
> diberikan server tetap tidak bisa dipalsukan dari sisi aplikasi.
>
> Buka HD tanpa login bekerja karena keputusan HD/SD di aplikasi diambil di
> klien. Bila server sama sekali tidak mengirim `channel_url_hd` untuk tamu,
> tidak ada URL HD yang bisa diputar dan pemutar tetap aman di SD.
>
> Diuji pada Drama ID **2026.11.2** (`com.stream.newdrakorid`, versionCode 12).
> Versi lama (2026.10.1) memakai struktur kelas/obfuscation berbeda, sehingga
> sebagian hook bisa tidak terpasang; gunakan versi terbaru untuk hasil penuh.

Karena APK tidak disentuh, signature aplikasi tetap asli sehingga
login Google (Google Sign-In) tetap berfungsi.

---

## Persyaratan

- Perangkat **rooted** (KernelSU / Magisk).
- **LSPosed** (via Zygisk) sudah terpasang dan aktif.
- Android 11+ (karena memakai `forceQueryable`).

---

## Cara install

1. Ambil APK modul hasil build:
   `work/lsposed-module/build/NimeNoLimit.apk`
   (atau build sendiri, lihat bagian **Build dari source**).

2. Pasang di perangkat:
   ```bash
   adb install -r NimeNoLimit.apk
   ```
   atau buka file APK langsung di HP.

3. Buka **LSPosed Manager** → tab **Modules**.
   Modul *NimeNoLimit* akan muncul di daftar.

4. Aktifkan modul (toggle ON).

5. Buka **Scope** modul, centang aplikasi target yang ingin dipatch.

6. **Restart** aplikasi target:
   ```bash
   adb shell am force-stop <package.target>
   adb shell am start -n <package.target>/.MainActivity
   ```

---

## Cara pakai / verifikasi

- Setelah aplikasi target dibuka ulang, fitur premium & kuota tak terbatas
  langsung aktif, iklan hilang, dan tidak ada popup izin / notifikasi.
- Cek log hook aktif:
  ```bash
  adb logcat -d | grep -i "NimeNoLimit"
  ```
  Harus muncul baris seperti:
  ```
  NimeNoLimit: hooked SharedPreferencesImpl#getAll
  NimeNoLimit: blocked google_mobile_ads channel handler
  ```
- Cek tidak ada crash:
  ```bash
  adb logcat -d | grep -iE "FATAL|AndroidRuntime"
  ```

---

## Build dari source

Butuh: JDK, Android SDK build-tools, `aapt2`, `d8`, `zipalign`, `apksigner`.

```bash
cd work/lsposed-module
SDK=$HOME/android-sdk
D=$SDK/build-tools/36.0.0

# compile
rm -rf build && mkdir -p build/classes
javac -source 8 -target 8 -d build/classes \
  -cp $SDK/platforms/android-36/android.jar \
  $(find stub src -name '*.java')

# dex
mkdir -p build/module_classes build/dex
cp -r build/classes/com build/module_classes/
$D/d8 --min-api 24 --output build/dex/ $(find build/module_classes -name '*.class')

# resources
$D/aapt2 compile --dir res -o build/res.zip
$D/aapt2 link -o build/resources.apk -I $SDK/platforms/android-36/android.jar \
  --manifest AndroidManifest.xml build/res.zip --min-sdk-version 24 --target-sdk-version 36

# assemble (resources.arsc harus STORED + aligned)
rm -rf build/apk && mkdir -p build/apk/assets
cd build/apk && unzip -q ../resources.apk
cp ../dex/classes.dex classes.dex
cp ../../assets/xposed_init assets/xposed_init
cd .. && python3 - <<'EOF'
import os, zipfile
root = 'apk'; out = 'NimeNoLimit_unsigned.apk'
if os.path.exists(out): os.remove(out)
files = [(os.path.join(b, n), os.path.relpath(os.path.join(b, n), root))
         for b, _, ns in os.walk(root) for n in ns]
files.sort(key=lambda x: x[1])
with zipfile.ZipFile(out, 'w') as z:
    for p, a in files:
        z.write(p, a, zipfile.ZIP_STORED if a == 'resources.arsc'
                               else zipfile.ZIP_DEFLATED)
EOF

# sign
$D/zipalign -f 4 NimeNoLimit_unsigned.apk NimeNoLimit_aligned.apk
$D/apksigner sign --ks ../patch.keystore --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias patched --out NimeNoLimit.apk NimeNoLimit_aligned.apk
```

---

## Struktur repo

```
work/lsposed-module/
├── AndroidManifest.xml          # manifest modul
├── assets/xposed_init           # entry point modul
├── res/values/arrays.xml        # daftar scope
├── src/com/ndeso17/nimesnolimit/
│   ├── MainHook.java            # dispatch per package
│   ├── DramaIdHook.java         # Drama ID (native) ads-free + anti-tamper
│   ├── AdBlocker.java           # blokir iklan
│   └── SettingsActivity.java    # activity info
├── stub/de/robv/android/xposed/ # API stub (compile-only)
└── build/NimeNoLimit.apk # hasil build siap install
```

---

## Disclaimer

Proyek ini dibuat untuk pembelajaran reverse engineering pada aplikasi yang
kamu miliki/kelola sendiri. Kamu bertanggung jawab mematuhi hukum dan
ketentuan layanan yang berlaku.
