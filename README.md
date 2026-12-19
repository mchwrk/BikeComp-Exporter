# BikeComp Exporter

**Download:** [signiertes Release-APK](https://github.com/mchwrk/BikeComp-Exporter/releases/latest) · Projektseite: https://mchwrk.de/projekte/bikecomp-exporter/

Android-App (`de.mchwrk.bikecompexporter`), die Fahrten vom **iGPSPORT BSC300** per Bluetooth LE als FIT-Dateien exportiert.
Stil wie mchwrk.de (Creme/Anthrazit, orange Akzentfarbe), Toolchain wie die anderen mchwrk-Apps (AGP 8.5.2, Kotlin 1.9.24, Compose-BOM 2024.06.00).


## Build

```bash
export JAVA_HOME=/pfad/zu/jdk-17-oder-neuer
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug     # Debug: de.mchwrk.bikecompexporter.debug
./gradlew :app:assembleRelease                                         # signiert mit keystore.properties (git-ignored; gleicher Schlüssel wie die anderen mchwrk-Apps), sonst mit Debug-Schlüssel
```
Version nur in `app/build.gradle.kts` pflegen.

## Aufbau
- `protocol/` – reine Kotlin-Logik ohne Android-Imports (Rahmen, CRC-8, Strom-Zusammensetzung, FIT/CRC32-Prüfung, Formatierung), JVM-Tests mit echten Gerätebytes.
- `ble/Bsc300Link` – GATT-Verbindung, Notifications, Anfrage/Antwort mit Timeouts. Alle Fahrten-Befehle laufen auf UART-Kanal **a7e**.
- `data/` – Zielordner: Standard Download/BikeComp (MediaStore, ohne Berechtigung, keine Duplikate), optional eigener Ordner per SAF; Merker für bereits exportierte Fahrten.
- `ui/` – ViewModel + Compose-Oberfläche, `design/Theme.kt` (MCHWRK-Palette).

## Wichtig (am Gerät gelernt)
- `FILE_GET` nur mit Header-Byte 3 = `0x55` **auf Kanal a7e**; auf a9e startet das BSC300 neu.
- Die Geräte-Zeitstempel sind lokale Zeit (FIT-Epoche), nicht in die Telefon-Zeitzone umrechnen.
- Das Längenfeld im Header der Datei-Antwort ist nicht die Gesamtlänge (24 + pbSize + file_size gilt).

## Stand
Verifiziert am BSC300 (FW V1.62): Verbinden, komplette Liste (200 Fahrten, 20 pro Abfrage, Nachladen bis zum Ende), Export von 2 KB–99 KB inkl. Prüfsummen, Zielordner per SAF (Download/bsc300).
Massen-Export aller 200 Fahrten (19,5 MB, bis 291 KB je Datei) am 2026-11-11 verifiziert: alle Dateien gültig (FIT-CRC16), keine Duplikate.
Noch ungetestet: Koppeln aus der App heraus, andere Geräte als BSC300.

Lehre aus dem Nachladen: Index-Felder der Listenanfrage sind Protobuf-Varints (ab 128 zwei Byte), sonst schweigt das Gerät; Einträge hinter dem Listenende sind Müll (Gesamtzahl aus LIST_NUM_GET beachten).

## Lizenz

[MIT](LICENSE)
