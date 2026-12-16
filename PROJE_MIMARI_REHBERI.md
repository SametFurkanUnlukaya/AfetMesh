# AfetMesh — Kapsamlı Eğitim, Mimari ve Jüri Savunma Rehberi

Bu doküman, **AfetMesh** projesinin kuruluş vizyonundan bit ve byte seviyesindeki BLE paket tasarımına, Android donanım kısıtlamalarının nasıl aşıldığından tüm Kotlin dosyalarının sorumluluk haritasına kadar eksiksiz teknik başvuru kılavuzudur.

---

## 1. Vizyon–Kod Eşleşmesi: "Ne Hayal Ettik → Kodda Nasıl Başardık?"

| # | Hayalimiz / Problem Çözümü | Kodda Karşılığı (Sınıf & Dosya) | Kullanılan Mimari / Algoritma |
|---|---|---|---|
| **1** | Baz istasyonları ve internet çöktüğünde **eşleşmesiz (pairing olmadan)** Apple AirTag mantığıyla çalışan çevrimdışı BLE ağı kurmak | `BleEngine.kt` (`com.afet.mesh.ble`) | Sabit 16-bit Service UUID (`0000AF01-0000-1000-8000-00805F9B34FB`) üzerinde `setConnectable(false)` + `addServiceData(...)` ile connectionless BLE Advertising & `ScanFilter.setServiceUuid` ile sürekli tarama. |
| **2** | Yanlış alarmları önlemek için **manuel SOS butonu koymamak**; sistemi yalnızca şifreli görevlinin yolladığı `WAKE_UP` dalgasıyla uyandırmak | `VictimScreens.kt`, `RescuerDashboard.kt`, `MeshRouter.kt`, `MeshForegroundService.kt` | Kazazede bekleme ekranında manuel SOS/Köprü butonu yoktur. Görevli `afad` / `1122` ile giriş yapıp `PACKET_TYPE_WAKE_UP (0x01)` yayınlar; `MeshRouter` dalgayı çözer, `wakeUpEvents` yayınlar, arka planda `FullScreenIntent` ile cihazı uyandırır. |
| **3** | `WAKE_UP` tüm ülkeye yayılmasın diye **81 İl Şehir İzolasyonu** ve seyahat edenler için **24 saatlik şehir değişim uyarısı** | `CityCatalog.kt`, `MeshPacket.kt`, `MeshRouter.kt`, `CityChangeDetector.kt`, `MainActivity.kt` | Paketin 9. byte'ı `cityCode` (0 = Ulusal, 1..81 = Türkiye İl Plaka Kodu). Kazazede `cityCode != 0 && cityCode != localCity` ise paketi yoksayar (`filteredOutCityPacketCount++`). `CityChangeDetector` en fazla 24 saatte bir opsiyonel kaba konumla şehri kontrol edip onay `AlertDialog`'u açar. |
| **4** | Uyandırılan cihazda **30 sn sesli triyaj**; güvende olan **Köprü (Relay)** olsun, dokunamayan otomatik **Kazazede (SOS)** olsun | `AfetMeshViewModel.kt`, `EmergencyAlarmController.kt`, `VictimScreens.kt` | `enterEmergencyTriage()` 30'dan 0'a sayar ve `ToneGenerator` + `Vibrator` ile alarm çalar. `"GÜVENDEYİM"` -> `RELAY_SAFE` (`relayedPacketCount` canlı sayaç). `"YARDIM EDİN"` veya 30 sn dolumu -> `TRAPPED_SOS` (AMOLED `#000000` ekran + isteğe bağlı düdük). |
| **5** | Enkaz altında pili korumak için **<%25 Bencil Mod (Selfish Mode)** ile görevi dinamik paylaştırmak | `BatteryController.kt`, `BleEngine.kt`, `MeshRouter.kt` | `ACTION_BATTERY_CHANGED` (ve jüri `setSimulatedBattery` override'ı) `< 25` olduğunda `isLowBatteryMode = true` olur. `BleEngine` donanım taramasını kapatır (`ADVERTISE_MODE_LOW_POWER`); `MeshRouter` sadece `ownPacket` yayınlar. |
| **6** | Görevli ekranında **canlı işbirlikçi mesh topolojisi**, RSSI mesafe tahmini, tıbbi/pil öncelikli triyaj ve **dinamik büyük deprem simülatörü** | `RescuerDashboard.kt`, `TopologyLayoutEngine.kt`, `DiscoveredNode.kt`, `DisasterSimulatorEngine.kt`, `SimulationSheet.kt` | Sönümlü Yay-Kuvvet (`Damped Force-Directed Graph`) haritası, BFS bağlantı yolu vurgusu, klasik radar geçişi, `triageUrgencyScore` ve 14 cihazlık deprem senaryosu + Bencil Mod köprü devri (failover) fiziği. |

---

## 2. Uçtan Uca Sistem Akışı

Uygulama açıldığı andan itibaren tüm katmanlar tek yönlü reaktif `StateFlow` / `SharedFlow` veri akışıyla haberleşir:

```mermaid
flowchart TD
    App["AfetMeshApplication.onCreate()"] --> Container["AfetMeshContainer.initialize() (Singleton DI)"]
    Container --> Prefs["UserPrefs (deviceId, cityCode, medicalFlags, auth)"]
    Container --> Bat["BatteryController (ACTION_BATTERY_CHANGED + Override)"]
    Container --> Ble["BleEngine (BleTransport)"]
    Container --> Router["MeshRouter (Geofence + Dedup + TDM)"]
    Container --> City["CityChangeDetector (24h Konum Kontrolü)"]
    Container --> Sim["DisasterSimulatorEngine (Saha Fiziği)"]

    Main["MainActivity"] --> Gate["PermissionAndBluetoothGate"]
    Main --> VM["AfetMeshViewModel"]
    Gate -->|İzin + BT Hazır| Service["MeshForegroundService (connectedDevice + WakeLock)"]
    Service <--> Router
    VM <--> Router
    VM <--> Bat
    VM <--> City
    VM <--> Sim
    Router -->|enqueueBroadcast / startScanning| Ble
    Sim -->|onPacketReceived / markNodeStale| Router
    Router -->|discoveredNodes / meshEdges / wakeUpEvents| VM
    VM -->|StateFlow| UI["VictimScreens & RescuerDashboard (Mesh Topoloji / Radar)"]
```

### Adım Adım Çalışma Sırası
1. **Başlatma (`AfetMeshApplication` → `AfetMeshContainer`):** Android süreci başlar başlamaz `AfetMeshContainer.initialize(this)` çağrılır; `UserPrefs` ilk açılışta rastgele 4 karakterli `deviceId` üretir.
2. **İzin & Konum Kontrolü (`MainActivity`):**
   - `PermissionAndBluetoothGate` Android sürümüne göre izinleri (`BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, API ≤ 30 için `ACCESS_FINE_LOCATION`, Android 13+ için `POST_NOTIFICATIONS`) ister; kalıcı redde Uygulama Ayarları'na yönlendirir; Bluetooth kapalıysa `ACTION_REQUEST_ENABLE` sunar.
   - `LaunchedEffect(Unit)` içinde `viewModel.checkCityChangeIfDue()` çalışır; 24 saat dolmuşsa ve farklı ildeysek onay pop-up'ı çıkar. (Konum izni yoksa `null` döner, BLE taraması `neverForLocation` sayesinde etkilenmez.)
3. **Ön Plan Servisi (`MeshForegroundService`):** İzin ve Bluetooth hazır olunca `ServiceCompat.startForeground(..., FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)` ve `PARTIAL_WAKE_LOCK` ile arka plan döngüsünü başlatır.
4. **Sürekli Senkronizasyon (`AfetMeshViewModel` & `MeshForegroundService`):**
   - `combine(batteryState, operatingMode, profileFlow, operationCityCode)` her değişiklikte `BleEngine.updatePowerAndRolePolicy(...)` ve `MeshRouter.setSelfishMode(...)` günceller.
   - Görevli modunda `WAKE_UP` paketi (`cityCode = operationCityCode`), kazazede modunda `VICTIM_DATA` paketi (`cityCode = profile.cityCode`, `medicalFlags = profile.medicalFlags`) `MeshRouter.updateOwnPacket(...)` ile yayın sırasına koyulur.
5. **Dalga Yayılımı & Triyaj:** Havadan (veya `DisasterSimulatorEngine` / `LocalDeviceTestsTab` üzerinden) eşleşen şehirde `WAKE_UP` alındığında:
   - Ön plandaysa `AfetMeshViewModel` `wakeUpEvents` akışını yakalar ve `enterEmergencyTriage()` ile 30 sn alarm + sayaç başlatır.
   - Arka plandaysa `MeshForegroundService` `FullScreenIntent` yüksek öncelikli alarm bildirimi ve titreşim tetikler.

---

## 3. Byte ve Bit Düzeyinde Mühendislik (`MeshPacket.kt`)

Klasik (Legacy) BLE Advertising çerçevesi en fazla **31 byte** taşıyabilir. Bizim `BleEngine.kt` içinde gönderdiğimiz reklam çerçevesinin tam donanım bütçesi şöyledir:
- **Flags AD yapısı (Android otomatik ekler):** 3 byte
- **16-bit Service UUID (`0000AF01-...`):** 4 byte (`1 len + 1 type 0x03 + 2 UUID`)
- **Service Data Başlığı (`0x16` + 2-byte UUID):** 4 byte
- **`MeshPacket` Yükü:** **20 byte** (maksimum 20 byte payload sınırını tam kullanır; toplam hava paketi **3 + 4 + 4 + 20 = 31 byte**).

### 20 Byte'lık İkili (Binary) Paket Haritası

| Byte İndeksi | Alan Adı | Boyut | Değer Aralığı | Açıklama |
|---|---|---|---|---|
| `[0]` | `packetType` | 1 Byte | `0x01` / `0x02` | `0x01 = WAKE_UP`, `0x02 = VICTIM_DATA` |
| `[1..4]` | `deviceId` | 4 Byte | US-ASCII (`0-9`, `A-Z`) | Örn. `"K912"` (`[0x4B, 0x39, 0x31, 0x32]`) |
| `[5]` | `status` | 1 Byte | `0` / `1` | `0 = SAFE/RELAY_ONLY`, `1 = TRAPPED_NEED_HELP` |
| `[6]` | `batteryLevel` | 1 Byte | `0..100` | Pil yüzdesi |
| `[7]` | `bloodType` | 1 Byte | `0..7` | `BloodType` enum sırası (`A+`..`0-`) |
| `[8]` | `hopCount` | 1 Byte | `0..10` | Kaç cihazdan sektiği (`MeshRouter` max 8'de durdurur) |
| `[9]` | `cityCode` | 1 Byte | `0..81` | `0 = Ulusal`, `1..81 = Türkiye İl Plakası` |
| `[10]` | `medicalFlags` | 1 Byte | `0..255` (`0x00..0xFF`) | 8 adet `MedicalCondition` için 8-bit Bitmask |
| `[11..14]` | `firstHopRelayId` | 4 Byte | US-ASCII | Kaynağı (`hop 0`) havadan ilk yakalayan ara cihaz ID (`hop 0` iken `"NONE"`) |
| `[15]` | `firstHopRssi` | 1 Byte (Signed) | `-127..0` | `firstHopRelayId` cihazının kaynağı duyduğu dBm (`hop 0` iken `0`; `bytes[15].toInt()` ile işaretli okunur) |
| `[16..19]` | `lastHopRelayId` | 4 Byte | US-ASCII | Paketi en son ileten ara cihaz ID (`hop 0` iken `"NONE"`) |

`nextHop(relayDeviceId, measuredRssi)` kuralı: `hop 0 → 1` geçişinde `firstHopRelayId`, `firstHopRssi` (`-127..-1` aralığına sıkıştırılmış) ve `lastHopRelayId` atanır; `hop >= 1` sonraki aktarımlarda `firstHopRelayId` ve `firstHopRssi` **asla ezilmez**, yalnızca `lastHopRelayId` ve `hopCount + 1` güncellenir. Böylece `A -> B -> C -> Görevli` zincirinde `A-B` bağlantısı kaybolmaz.

### 8 Hastalığı Tek Byte'a Sıkıştırma (Bitmask) ve Sign-Extension Koruması

Her hastalık bir bit indeksine (`bitIndex = 0..7`) atanır ve bit maskesi `1 shl bitIndex` ile üretilir:

| Bit | `1 shl bit` (Hex) | `MedicalCondition` |
|---|---|---|
| Bit 0 | `0x01` (`0000_0001`) | `HEART_VASCULAR` (Kalp/Damar) |
| Bit 1 | `0x02` (`0000_0010`) | `ASTHMA_COPD` (Astım/KOAH) |
| Bit 2 | `0x04` (`0000_0100`) | `DIABETES_INSULIN` (Diyabet/İnsülin) |
| Bit 3 | `0x08` (`0000_1000`) | `EPILEPSY` (Epilepsi) |
| Bit 4 | `0x10` (`0001_0000`) | `PHYSICAL_DISABILITY` (Fiziksel Engel) |
| Bit 5 | `0x20` (`0010_0000`) | `REGULAR_MEDS_DIALYSIS` (Düzenli İlaç/Diyaliz) |
| Bit 6 | `0x40` (`0100_0000`) | `HEARING_SPEECH_IMPAIRMENT` (İşitme/Konuşma Engeli) |
| Bit 7 | `0x80` (`1000_0000`) | `PREGNANT_INFANT` (Hamile/Bebekli) |

- **Kodlama (`MedicalCondition.encodeFlags`):** Seçilen etiketler Bitwise OR (`flags = flags or condition.bitMask`) ile toplanır. Örneğin *Astım/KOAH* (`0x02`) + *Hamile/Bebekli* (`0x80`) seçildiğinde `0000_0010 | 1000_0000 = 1000_0010` (**130**, `0x82`) tek byte olarak `[10]` konumuna yazılır.
- **Kritik Java/Kotlin Byte Tuzağı ve Çözümü:** JVM'de `Byte` işaretlidir (`-128..127`). Eğer bit 7 (`0x80 = 128`) set edilirse `Byte` olarak değeri `-128` olur ve `bytes[10].toInt()` yapıldığında işaret genişletmesi (sign-extension) yüzünden `0xFFFFFF82` (`-126`) elde edilir! Bu hatayı önlemek için `MeshPacket.fromByteArray` içinde **zorunlu olarak unsigned maskeleme** yapılır:
  ```kotlin
  val cityCode = bytes[9].toInt() and 0xFF
  val medicalFlags = bytes[10].toInt() and 0xFF
  ```
  Ardından `MedicalCondition.decodeFlags(medicalFlags)` fonksiyonu `(masked and it.bitMask) != 0` kontrolüyle 8 hastalığı kayıpsız geri çözer.

---

## 4. Kritik Zorlukları (Edge-Case) Nasıl Aştık?

### A. Broadcast Storm (Sonsuz Döngü) Koruması (`MeshRouter.kt`)
Mesh ağlarında A → B → A → B sonsuz yankı fırtınası birkaç saniyede BLE kanalını kilitler. `MeshRouter` bunu 4 katmanlı kalkanla önler:
1. **Kendi Paketi Filtresi:** `if (packet.deviceId == localDeviceIdProvider()) return` — cihaz kendi yayınını havada geri duyduğunda yoksayar.
2. **Hop Sınırı (`MAX_RELAY_HOP_COUNT = 8`):** `hopCount >= 8` olan paketler Görevli listesinde güncellenir (`discoveredNodes`), fakat `shouldRelayLocked` `false` döndürdüğü için bir daha aktarılmaz.
3. **Zaman Damgalı LRU Önbelleği (`dedupCache`):** `LinkedHashMap<String, DedupEntry>(128, 0.75f, true)` ile en az kullanılanı atan LRU önbelleği tutulur. Aynı `deviceId`'den **12 saniye (`DEFAULT_DEDUP_TTL_MS = 12_000L`)** içinde tekrar paket gelirse relay reddedilir.
4. **Acil Durum Kritikleşme İstisnası:** 12 saniyelik pencere dolmadan aynı cihaz `SAFE (0)` durumundan `TRAPPED (1)` durumuna geçmişse veya `packetType` değişmişse (`WAKE_UP`), `if (packet.status > existing.status) return true` kuralıyla beklemeden hemen aktarılır!

### B. Tek BLE Kanalında 10+ Kazazedeyi Ezilmeden Aktarma (Round-Robin TDM)
Android donanımı aynı anda tek bir BLE Advertising çerçevesi yayınlayabilir. Köprü telefon 10 farklı kazazede duyduğunda yalnızca sonuncuyu yayınlamak yerine **Zaman Bölmeli Çoklama (Time-Division Multiplexing — `DEFAULT_RELAY_SLOT_MS = 2_500L`)** kullanır:
- `buildActiveBroadcastCycleLocked()` her slotta şu öncelik sırasıyla bir liste kurar:
  1. Aktif `WAKE_UP` aktarım paketi (60 sn geçerlilikle)
  2. Cihazın kendi paketi (`ownPacket`)
  3. `TRAPPED_NEED_HELP` paketleri (düşük `hopCount` ve en taze olan önce)
  4. `SAFE_RELAY_ONLY` paketleri
- `tdmLoopJob` her **2.5 saniyede** `roundRobinCursor` imlecini bir ilerletir (`index = roundRobinCursor % cycle.size`), sıradaki paketi `BleTransport.enqueueBroadcast(selectedPacket)` ile yayınlar ve `relayedPacketCount` sayacını artırır.

### C. Android Scan Throttling, Ekran Kapalı Çalışma ve <%25 Bencil Mod (`BleEngine.kt`)
1. **Scan Throttling (30 sn'de 5 tarama limiti):** Android 7+ sürümlerinde 30 saniyede 5'ten fazla `startScan` çağrısı sessizce engellenir. `BleEngine` taramayı sürekli açık tutar ve `recentScanStartTimestamps` kayan penceresiyle 30 saniyede en fazla **4** başlatmaya izin verir (`MAX_SCAN_STARTS_PER_WINDOW = 4`); limit dolarsa en eski zaman damgası düşene kadar otomatik `delay` ile erteler.
2. **Advertising Debounce & Tazeleme:** Paket değişimlerinde donanımın boğulmaması için `Mutex` + **500 ms** debounce ve uzun süreli yayınların düşmemesi için **15 saniyelik** periyodik yenileme (`ADVERTISE_REFRESH_INTERVAL_MS`) uygulanır.
3. **Ekran Kapalıyken Çalışma:** `ScanFilter.Builder().setServiceUuid(SERVICE_PARCEL_UUID)` ile donanım filtresi verilir (Android, filtresiz arka plan taramalarını ekran kapanınca durdurur, UUID filtreli taramalara izin verir). `MeshForegroundService` ise `connectedDevice` ön plan tipi ve `PARTIAL_WAKE_LOCK` ile CPU'nun taramayı kesmesini önler.
4. **Donanım Seviyesinde Bencil Mod (`isLowBatteryMode && !isRescuerMode`):** Pil `< %25` olduğunda `stopHardwareScan()` taramayı kapatır, `startHardwareAdvertisingLocked` `ADVERTISE_MODE_LOW_POWER` + `ADVERTISE_TX_POWER_MEDIUM` profiline geçer ve `MeshRouter.setSelfishMode(true)` yalnızca `ownPacket`'ı yayında bırakır.

### D. İşbirlikçi BLE Topoloji Haritalama (`MeshRouter.kt` & `TopologyLayoutEngine.kt`)
1. **Dedup Öncesi Fiziksel Kenar Kaydı:** Bir paket 12 sn `dedupCache` yüzünden tekrar yayınlanmasa bile `onPacketReceived` içinde `shouldRelayLocked` kontrolünden **önce** `recordTopologyEdgesLocked` çağrılır. Böylece aynı kaynağı duyan farklı köprüler (`A` hem `B` hem `D` üzerinden) üçgen/mesh çevrimi olarak graf yapısına eklenir (`hop 0`, `hop 1`, `hop >= 2` kuralları).
2. **EMA Yumuşatma ve Bayatlama Yaşam Döngüsü:** Aynı iki düğüm arasındaki `MeshEdge` güncellenirken beton/yansıma sıçramalarını azaltmak için `smoothedRssi = oldRssi * 0.7 + newRssi * 0.3` uygulanır. 30 saniye güncellenmeyen kenarlar hemen silinmez, `isStale = true` (kesikli çizgi) olur; 90 saniye (`DEFAULT_EDGE_EXPIRE_THRESHOLD_MS`) sonunda tamamen temizlenir.
3. **Damped Force-Directed Graph & İnteraktif BFS Yol Vurgusu (`TopologyLayoutEngine`):** Görevli `(0, 0)` merkezinde sabitlenir; keşfedilen düğümler `deviceId.hashCode()` ile deterministik başlangıç açısına konur. Coulomb itme + `estimatedDistanceMeters` tabanlı Hooke yay çekimi, `damping = 0.82f` hız sönümlemesi ve `MAX_RADIUS = 0.86f` sınır kilidiyle titremesiz yerleşir. Herhangi bir düğüme dokunulduğunda `findPathToRescuer` BFS ile `A → B → C → Görevli` yolunu bulup vurgular.

---

## 5. Dosya Dosya Tam Sözlük

### Ana Kaynak Dosyaları (`app/src/main/java/com/afet/mesh/`)
1. **`AfetMeshApplication.kt`**: `Application.onCreate()` içinde `AfetMeshContainer.initialize(this)` çağırarak tüm singleton bağımlılık grafiğini ayağa kaldırır.
2. **`AfetMeshContainer.kt`**: `userPrefs`, `batteryController`, `alarmController`, `bleEngine`, `meshRouter`, `cityChangeDetector`, `simulatorEngine` ve `operatingMode` akışını tutan thread-safe Service Locator.
3. **`AfetMeshViewModel.kt`**: UI ile çekirdek katmanları bağlar; 30 sn `enterEmergencyTriage()` sayacını, `loginRescuer()` / `logoutRescuer()` oturumunu, `saveProfile()` işlemini, 24 saatlik şehir değişim onayını ve simülatör aksiyonlarını yönetir.
4. **`MainActivity.kt`**: Koyu tema üzerinde `PermissionAndBluetoothGate`, mod seçimi (`ModeSelectionScreen`), TopAppBar'daki simülasyon/çıkış ikonları, `FullScreenIntent` yakalama (`handleWakeUpIntent`) ve 24 saatlik şehir değişikliği `AlertDialog`'unu barındırır.
5. **`ble/BleEngine.kt`**: `BleTransport` sözleşmesini uygulayan üretim BLE katmanı. `BluetoothAdapter.ACTION_STATE_CHANGED` takibi, `SecurityException` koruması, 30s/4 scan throttle, 500ms advertise debounce ve Bencil Mod donanım politikasını yürütür.
6. **`model/CityCatalog.kt`**: Türkiye'nin 81 ilini plaka kodu (1..81) ve enlem/boylam ile tutar (`CityCatalog.cities`); isim normalizasyonu (`findByName`) ve internet yokken en yakın ili bulan Haversine `findNearestCity()` fonksiyonlarını içerir.
7. **`model/MeshPacket.kt`**: 20 byte'lık topoloji uyumlu BLE paketi (`firstHopRelayId`, `firstHopRssi`, `lastHopRelayId` dahil), `BloodType` (0..7), 8-bit `MedicalCondition` bitmask'ı, `toByteArray()`, `fromByteArray()`, `fromByteArrayOrNull()` ve `nextHop(relayDeviceId, measuredRssi)` mantığını sağlar.
8. **`model/DiscoveredNode.kt`**: Keşfedilen düğüm veri modeli, `MeshEdge` yönsüz bağlantı kenarı modeli, `RssiDistanceEstimator` mesafe/yakınlık hesaplayıcısı ve `triageUrgencyScore` aciliyet puanlamasını içerir.
9. **`power/BatteryController.kt`**: `ACTION_BATTERY_CHANGED` alıcısı ve jüri simülasyonu `setSimulatedBattery(level: Int?)` ile `batteryState` (`isLowBatteryMode = effectiveLevel < 25`) yayınlar.
10. **`power/CityChangeDetector.kt`**: `checkIfDue(force)` ile en fazla 24 saatte bir kez `AndroidCityLocationResolver` (`LocationManager` + `Geocoder` + offline Haversine fallback) üzerinden şehir değişimini algılar; reddedilirse 24 saat susturur.
11. **`power/EmergencyAlarmController.kt`**: `ToneGenerator` (`STREAM_ALARM`) + `VibratorManager`/`Vibrator` ile `startTriageAlarm`, `stopTriageAlarm` ve `startWhistleBeacon` ses/titreşim döngülerini `try/catch` korumalı çalıştırır.
12. **`power/UserPrefs.kt`**: Kalıcı 4 karakterli `deviceId`, Ad-Soyad, Kan Grubu, `cityCode`, `medicalFlags`, son şehir kontrol zamanı ve Görevli oturum/operasyon şehrini `SharedPreferences` + `profileFlow` üzerinden yönetir.
13. **`router/MeshRouter.kt`**: Geofenced şehir izolasyonu, 12 sn LRU deduplication, `hopCount >= 8` sınırı, 2.5 sn Round-Robin TDM, `WAKE_UP` yayılımı, 30 sn `isStale` takibi ve `triageUrgencyScore` sıralamasını uygular.
14. **`service/MeshForegroundService.kt`**: `connectedDevice` ön plan servisi, `PARTIAL_WAKE_LOCK`, canlı durum bildirimi ve kullanıcı durum seçmemişken gelen `WAKE_UP` için `FullScreenIntent` alarm bildirimi üretir.
15. **`simulator/DisasterSimulatorEngine.kt`**: 14 cihazlık Büyük Deprem Senaryosu, Auto-Tick (`1x/5x/10x`), Görevli Yürüyüşü, Enkaz/Beton Zayıflaması ve Bencil Modda kopan multi-hop köprü fiziğini simüle eder.
16. **`ui/theme/Theme.kt`**: `AfetColors` (AMOLED `#000000`, acil kırmızı, güvenli zümrüt, görevli turkuaz) ve `AfetMeshTheme` koyu acil durum temasını tanımlar.
17. **`ui/components/PermissionAndBluetoothGate.kt`**: SDK sürümüne göre çalışma zamanı izinlerini ister, kalıcı redde Uygulama Ayarlarına yönlendirir, BT kapalıysa `ACTION_REQUEST_ENABLE` sunar.
18. **`ui/components/CityPickerDialog.kt`**: 81 il (+ isteğe bağlı `00 Ulusal`) arasında plaka veya şehir adıyla arama yapılabilen seçici pencere.
19. **`ui/components/SimulationSheet.kt`**: 3 sekmeli tam ekran `SimulationControlDialog` (*Saha & Fizik*, *Sanal Cihazlar*, *Yerel Test*).
20. **`ui/victim/VictimScreens.kt`**: Sadeleştirilmiş Bekleme ekranı (profil + 8 hastalık chip'i + şehir seçici), 30 sn Triyaj ekranı, Canlı Köprü ekranı ve AMOLED Siyah SOS ekranı.
21. **`ui/rescuer/RescuerDashboard.kt`**: `RescuerLoginScreen` (`afad`/`1122` + operasyon şehri), `Mesh Topoloji` (interaktif yay-kuvvet grafı + seçili düğüm bağlantı yolu kartı) ve `Klasik Radar` geçişli `RescuerRadarCard`, misafir şehir filtresi switch'i ve tıbbi/pil öncelik rozetli Akıllı Triyaj kartları (`TriageNodeCard`).
22. **`ui/rescuer/TopologyLayoutEngine.kt`**: Damped Force-Directed Graph fizik motoru (`DAMPING = 0.82f`, Coulomb itmesi, Hooke yay çekimi, sınır kilidi) ve BFS bağlantı yolu bulucusunu içerir.

### Birim Test Dosyaları (`app/src/test/java/com/afet/mesh/`)
23. **`model/MeshPacketTest.kt`** (21 test): 20 byte paket kodlama/çözme, negatif `firstHopRssi` işaret korunumu, `hop 0 -> 1 -> 2` zinciri, `MeshEdge` alfabetik sıralama ve 81 il `CityCatalog` testleri.
24. **`router/MeshRouterTest.kt`** (16 test): Kendi paketini yoksayma, `hopCount >= 8`, 12 sn LRU dedup & `SAFE -> TRAPPED` kritikleşme, dedup öncesi üçgen topoloji kenar kaydı, EMA (0.7/0.3), 30s bayat / 90s kenar temizleme, 2.5 sn TDM Round-Robin, Bencil Mod, şehir izolasyonu, misafir filtresi ve tıbbi öncelik sıralaması.
25. **`power/CityChangeDetectorTest.kt`** (3 test): 24 saatlik bekleme penceresi, kabul/red davranışı, izinsiz güvenli çalışma.
26. **`simulator/DisasterSimulatorEngineTest.kt`** (4 test): 14 cihazlık deprem senaryosu + çok sekmeli topoloji kenarları ve `< %25` Bencil Modda kenar bayatlaması + alternatif köprü failover testleri.
27. **`ui/rescuer/TopologyLayoutEngineTest.kt`** (2 test): Sönümlü fizik sınır kilidi ve kopan kenar yerine aktif köprü yolunu seçen BFS testleri.

---

## 6. Sunum & Jüri Savunma Rehberi (Olası Teknik Sorular ve Cevaplar)

1. **"RSSI'dan mesafeyi nasıl hesaplıyorsunuz? Enkaz altında duvar varken metre hesabı sapmaz mı?"**
   - `RssiDistanceEstimator.estimateDistanceMeters` fonksiyonunda **Log-Distance Path Loss** modeli kullanıyoruz:
     $$d = 10^{\frac{TxPower_{1m} - RSSI}{10 \cdot n}}$$
     Burada $TxPower_{1m} = -59.0\text{ dBm}$ ve enkaz/bina içi sönümleme katsayısı $n = 2.5$ alınır; sonuç $0.1\text{ m} - 100.0\text{ m}$ aralığına sınırlandırılır.
   - **Mühendislik Savunması:** Beton/moloz RSSI'yı düşürdüğünde mutlak metre yerine göreli sinyal eğilimi önemlidir. Bu yüzden arayüzde hem yaklaşık metre hem de **"Çok Yakın / Orta / Uzak"** (`ProximityLabel`) kategorisi gösteriyoruz; görevli yürüyüş yaptıkça RSSI'nın artıp azalması yön bulmayı (homing) sağlar. Ayrıca simülatörümüzdeki *Beton Zayıflaması* slider'ı ile bu fiziksel etkiyi canlı kanıtlayabiliyoruz.

2. **"Bluetooth tarama izni için neden `neverForLocation` koydunuz ama sonra `ACCESS_COARSE_LOCATION` eklediniz? Çelişki değil mi?"**
   - Hayır, bilinçli bir gizlilik ve dayanıklılık ayrımıdır. `BLUETOOTH_SCAN` üzerindeki `neverForLocation` bayrağı sayesinde BLE Mesh ağı konum izni **reddedilse bile** %100 çalışır; Google Play politikalarına uyumludur. `ACCESS_COARSE_LOCATION` ise yalnızca **opsiyonel** olarak 24 saatte bir il sınır kontrolü (`CityChangeDetector`) için istenir; kullanıcı vermezse uygulama asla çökmez ve BLE ağını kesmez.

3. **"Kötü niyetli biri sahte `WAKE_UP` paketi yayınlayıp bir şehri paniğe sürükleyemez mi? Güvenlik nasıl sağlanıyor?"**
   - Şu anki fazda kurumsal uygulama içi erişim (`afad` / `1122`) ve 81 il bazlı geofence izolasyonu ile kontrolsüz ulusal yayılım engellenmiştir. Legacy BLE'de 31 byte hava çerçevesinin 20 byte'lık payload sınırı topoloji alanlarıyla birlikte tam kullanılmaktadır; üretim fazında ise Android 8+ **BLE 5 Extended Advertising** (254 byte'a kadar yük kapasitesi) veya ayrı bir `ScanResponse` çerçevesi üzerinden **HMAC-SHA256 / Ed25519 kriptografik imza** ve zaman damgalı nonce taşınarak sahte `WAKE_UP` paketleri tamamen engellenebilir.

4. **"Pil tüketimi gerçekten günlerce dayanır mı?"**
   - Üç katmanlı güç savunmamız var: (1) Pil `< %25` olunca **Bencil Mod** ile en çok enerji harcayan sürekli BLE tarama radyosunu tamamen kapatıyoruz ve reklam gücünü `ADVERTISE_MODE_LOW_POWER` seviyesine çekiyoruz; (2) Enkaz modunda ekranı saf **AMOLED Siyah (`#000000`)** yaparak ekran piksellerinin güç çekmesini sıfıra yaklaştırıyoruz; (3) Triyaj alarmını 30 saniye sonunda otomatik susturuyoruz.

5. **"Aynı enkazda 200 telefon olursa BLE kanalı kilitlenmez mi (Ölçeklenebilirlik)?"**
   - `MeshRouter` dört mekanizmayla ölçeklenir: (1) `cityCode` izolasyonu çevre illerden gelen gürültüyü keser; (2) 12 sn LRU deduplication aynı paketin tekrarını %90+ azaltır; (3) `hopCount < 8` sınırı dalga çapını sınırlar; (4) `TRAPPED` ve düşük pil öncelikli Round-Robin TDM sırası kritik kazazedelerin aç kalmasını (starvation) önler.

6. **"Testleri gerçek cihaz olmadan nasıl doğruladınız?"**
   - Çekirdek tüm algoritmalar (`MeshPacket`, `MeshRouter`, `CityChangeDetector`, `DisasterSimulatorEngine`, `TopologyLayoutEngine`) Android Framework bağımlılığından soyutlanmış (`BleTransport` arayüzü ve sanal saat enjeksiyonu) olup **46 adet JVM Unit Testi** ile doğrulanmıştır; ayrıca uygulama içindeki 3 sekmeli **Deprem Saha Simülatörü** tek cihaz üzerinde 14+ sanal cihazla fiziksel saha testini canlı çalıştırır.


---

## 7. Adım Adım Paket Yolculuğu (Byte & Graf İzleme Örneği)

Aşağıdaki senaryo, Büyük Deprem Senaryosu'ndaki **`C104`** (*C Blok Asma Kat*, `cityCode = 34`, `EPILEPSY` bitmask, pil `%42`) cihazının ürettiği paketin önce **`R290`** (*Sokak Köprü*), ardından **`R771`** (*Avlu Köprü*) üzerinden Görevli cihazına (`RESC`) ulaşırken 20 byte'lık paketin topoloji alanlarının adım adım nasıl değiştiğini ve `MeshRouter`'da hangi `MeshEdge` kenarlarını oluşturduğunu gösterir.

### `C104 → R290 → R771 → Görevli (RESC)` Adım Adım İzleme Tablosu

| Adım | Verici → Alıcı | Ölçülen RSSI | `[8] hopCount` | `[11..14] firstHopRelayId` | `[15] firstHopRssi` | `[16..19] lastHopRelayId` | Alıcı `MeshRouter`'da Oluşan `MeshEdge` Kenarları |
|---|---|---|---|---|---|---|---|
| **1 (Üretim)** | `C104` yayınlar | — | `0` | `"NONE"` | `0` | `"NONE"` | Kaynak cihaz `hop 0` ile yayın yapar; topoloji başlangıcı temizdir. |
| **2 (İlk Sekme)** | `C104` → **`R290`** yakalar (`-77 dBm`) ve `nextHop("R290", -77)` ile yayınlar | `-77 dBm` | `1` | `"R290"` | `-77` | `"R290"` | `R290` kendi grafına `(C104, R290)` (`-77.0 dBm`) ekler. Paketin `firstHopRelayId`, `firstHopRssi` ve `lastHopRelayId` alanlarını doldurur. |
| **3 (İkinci Sekme)** | `R290` → **`R771`** yakalar (`-68 dBm`) ve `nextHop("R771", -68)` ile yayınlar | `-68 dBm` | `2` | **`"R290"`** *(korundu!)* | **`-77`** *(korundu!)* | **`"R771"`** *(güncellendi)* | `R771` (`hop 1` kuralıyla) kendi grafına `(R290, R771)` (`-68.0 dBm`) ve `(C104, R290)` (`-77.0 dBm`) ekler. `firstHop*` alanlarını ezmez! |
| **4 (Görevli Alımı)** | `R771` → **Görevli (`RESC`)** yakalar (`-65 dBm`) | `-65 dBm` | `2` | `"R290"` | `-77` | `"R771"` | `RESC` (`hop >= 2` kuralıyla) `(RESC, R771)` (`-65.0 dBm`) VE `(C104, R290)` (`-77.0 dBm`) kenarlarını ekler. `R771` kendi doğrudan paketini de (`hop 0`, `-61 dBm`) ve `R290` kendi paketini (`hop 0`, `-66 dBm`) gönderdiğinde tüm `C104–R290–R771–RESC` zinciri eksiksiz tamamlanır! |

### 20 Byte Legacy BLE Sınırı ve Mühendislik Trade-Off'u

Legacy BLE Advertising hava çerçevesinin donanım sınırı **31 byte**'tır (`3B Flags + 4B UUID + 4B Service Data Header + 20B MeshPacket = 31B`). Bu 20 byte'lık katı bütçe içinde tüm rota dizisini (`List<DeviceId>`) paketlemek mümkün değildir:
- **1-hop ve 2-hop zincirler:** `firstHopRelayId`, `firstHopRssi` ve `lastHopRelayId` alanları + köprülerin kendi `hop 0` / `hop 1` yayınları sayesinde 1-hop (`A → B → Görevli`) ve 2-hop (`A → B → C → Görevli`) zincirlerdeki **tüm kenarlar kayıpsız olarak yeniden kurulur**.
- **3+ hop zincirler (Bilinçli Trade-Off):** `hopCount >= 3` olduğunda aradaki 2., 3. ara köprülerin ID'leri tek pakette sıkıştırılır; ancak **enkaz altındaki kazazedenin ilk çıkış noktası (`firstHopRelayId` + `firstHopRssi`)** ve **görevliye sinyali teslim eden son kapı (`lastHopRelayId`)** her koşulda korunur. Böylece görevli hem sinyalin enkazdan ilk hangi kapıdan çıktığını hem de kendisinin hangi yüzey köprüsüne bağlandığını sıfır ekstra paket maliyetiyle görür.

---

## 8. `TopologyLayoutEngine` Fizik Sabitleri ve Simülatör Topoloji Haritası

### Sönümlü Yay-Kuvvet (Force-Directed Graph) Sabitleri (`TopologyLayoutEngine.kt`)

| Sabit | Değer | Mühendislik Görevi |
|---|---|---|
| `DAMPING` | `0.82f` | Her adımda hız vektörünü %18 sönümler (`v = (v + F) * 0.82f`). Düğümlerin yay gibi sonsuza dek sallanmasını/titremesini engeller (~90 adımda kararlı dengeye oturur). |
| `MAX_SPEED` | `0.055f` | Tek bir fizik adımında bir düğümün kat edebileceği azami normalize mesafeyi sınırlar; Coulomb itmesi iki yakın düğümü harita dışına fırlatamaz. |
| `MAX_RADIUS` | `0.86f` | Görevli merkezli birim çemberde (`0.0..1.0`) düğümleri en fazla `0.86` yarıçapında kilitleyerek etiketlerin radar çerçevesinden taşmasını önler. |
| `MIN_NON_PINNED_RADIUS` | `0.16f` | Görevli dışındaki düğümlerin merkez `(0, 0)` noktasındaki yeşil `GÖREVLİ` düğümüyle üst üste binmesini engeller. |
| `REPULSION_K` | `0.0042f` | Bağlı olmayanlar dahil tüm düğüm çiftleri arasındaki Coulomb itme katsayısı; etiketlerin birbirini kapatmasını önler. |
| `ACTIVE_SPRING_K` | `0.085f` | Aktif (`!isStale`) kenarlar için Hooke yay sertliği. Hedef uzunluk `targetRestLength(estimatedDistanceMeters)` ile logaritmik ölçeklenir (`0.22..0.72`). |
| `STALE_SPRING_K` | `0.025f` | Bayat/kopmuş (`isStale = true`) kenarların zayıf yay sertliği; kopan düğümün haritayı bozmadan ayrışmasını sağlar. |

### 14 Cihazlık Büyük Deprem Senaryosu Topoloji Haritası (`DisasterSimulatorEngine.kt`)

| Köprü / Kaynak | Rol & Pil | Taşıdığı / Bağlı Olduğu Düğümler | Notlar |
|---|---|---|---|
| **Doğrudan (`hop 0`)** | Kazazedeler | `K912` (%11, *Kalp + Diyaliz*), `E218` (%64, *Diyabet*), `F601` (%74) | Görevli menzilinde doğrudan algılanır (`firstHopRelayId = "NONE"`). |
| **`R771`** (*Avlu Köprü*) | Köprü (`%82`) | `E405` (%19, *Astım + İşitme*, hop 1), `G719` (%88, hop 1), `R554` (%91, hop 1) + 2-hop son kapısı (`C104`, `D512`) | En yüksek pilli ana yüzey köprüsüdür; `R290` Bencil Moda düşünce yedek köprü olarak devralır. |
| **`R290`** (*Sokak Köprü*) | Köprü (`%29` sınır) | `B308` (%27, *Hamile/Bebekli*, hop 1), `C104` (%42, *Epilepsi*, hop 2 → `R771`) | **Bencil Mod demo köprüsü:** Pil %29'da başlar; -15% düşürülünce `%14 (< %25)` olur, kenarları `isStale` (kesikli) olur ve trafik `R771`'e kayar. |
| **`R554`** (*Park Güvenli*) | Köprü (`%91`, hop 1 via `R771`) | `D512` (%58, *Fiziksel Engel*, hop 2 → `R771`) | Katmanlı 2-hop zincir (`D512 → R554 → R771 → Görevli`) örneğidir. |
| **`M303`, `M101`, `M202`** | Komşu Şehir Misafirleri | `M101` (%22, komşu il #1), `M303` (%76, komşu il #1 köprü), `M202` (%67, komşu il #2) | Geofence gereği varsayılan olarak gizlidir (`filteredOutCityPacketCount = 3`); **"Misafir / Diğer Şehirleri de Göster"** açılınca misafir rozetiyle görünür. |

---

## 9. Hocaya Canlı Sunum ve Demo Akışı (3 Dakikalık Senaryo)

1. **0:00 – 0:45 | Yetkili Girişi, 14 Cihazlık Saha & Şehir İzolasyonu**
   - Ana ekranda **"Arama Kurtarma Görevlisi Modu"**na girin; kullanıcı adı **`afad`**, şifre **`1122`** ve Operasyon Şehri **`34 İstanbul`** seçip giriş yapın.
   - Sağ üst bardaki **Simülasyon (`Science`)** ikonuna dokunun → **Saha & Fizik** sekmesinde **"Büyük Deprem Senaryosu Başlat (14 Cihaz)"** butonuna basın → **"Görevli Radarına Geç"** deyin.
   - Ekranda *"11 düğüm"* göründüğünü ve üst kartta **"Farklı şehir filtrelenen paket: 3"** yazdığını gösterip 81 il geofence izolasyonunu kanıtlayın; ardından **"Misafir / Diğer Şehirleri de Göster"** anahtarını açıp komşu il yolcularının (`M101`, `M202`, `M303`) misafir rozetiyle nasıl geldiğini (ve tekrar kapatarak gizlendiğini) gösterin.
   - Harita üstündeki **"Mesh Topoloji"** ↔ **"Klasik Radar"** chip'leri ile iki görünüm arasında tek dokunuşla geçiş yapıp tekrar **Mesh Topoloji** modunda kalın.

2. **0:45 – 1:45 | İnteraktif Topoloji Grafı ve `A → B → C → Görevli` BFS Yolu**
   - Force-Directed Graph üzerinde düğümlerin titremesiz yerleşimini ve aktif kenarlar üzerindeki metre (`~X.Xm`) etiketlerini gösterin; turuncu çerçeveli düğümlerin (`K912`, `E405`) `< %25` Bencil Modda olduğunu vurgulayın.
   - **`D512`** veya **`C104`** düğümüne dokunun: seçili kazazedenin kısa bilgi kartı açılır ve **`D512 → R554 → R771 → Görevli`** (veya `C104 → R290 → R771 → Görevli`) BFS bağlantısı haritada parlak amber renkle vurgulanır.
   - Aşağı kaydırıp **Akıllı Triyaj Listesi**'nde `K912` (%11 pil + *Kalp/Damar* + *Diyaliz*) ve `E405` (%19 pil + *Astım/KOAH* + *İşitme Engeli*) kazazedelerinin tıbbi ve pil öncelik puanıyla kırmızı çerçeveli en üstte sıralandığını gösterin.

3. **1:45 – 2:35 | Canlı `< %25` Bencil Mod Köprü Devri (Failover) & Enkaz Fiziği**
   - Üst bardan **Simülasyon** dialogunu açın → **Cihazlar (14)** sekmesine geçin.
   - **`R290` (*Sokak Köprü - %29 Sınır*)** kartında **`-15% Pil`** butonuna bir kez basın (pil `%14` olur ve köprü otomatik **Bencil Mod**'a geçip dinlemeyi/aktarmayı kapatır).
   - Dialogu kapatıp **Mesh Topoloji Haritası**'na dönün: **`B308–R290`** ve **`C104–R290`** eski kenarlarının **soluk kesikli çizgi (`isStale = true`)** olarak kaldığını, `R290`'ın **turuncu Bencil Mod çerçevesi** aldığını ve `B308` / `C104` kazazedelerinin otomatik olarak aktif köprü **`R771`** üzerinden yeni düz çizgilerle bağlandığını canlı gösterin!
   - *(Opsiyonel ek fizik)* Simülatördeki **Enkaz / Beton Kalınlığı (Zayıflama)** slider'ını `25 dB` civarına çekerek uzak cihazların doğrudan menzilden çıkıp aktif köprüler üzerinden çok sekmeli taşınmasını gösterin.

4. **2:35 – 3:00 | Kapanış: Kazazede Tarafı `WAKE_UP` & 24 Saatlik Şehir Algılama**
   - Simülasyon → **Yerel Test** sekmesinde önce **"Farklı Şehir (Trabzon)"** `WAKE_UP` butonuna basıp yerel cihazın uyanmadığını (izole edildiğini), ardından **"Aynı Şehir WAKE_UP (İstanbul)"** butonuna basarak 30 saniyelik sesli acil durum triyaj sayacını ve `"GÜVENDEYİM (Köprü)"` / `"YARDIM EDİN (AMOLED SOS)"` akışını canlı göstererek sunumu tamamlayın.
