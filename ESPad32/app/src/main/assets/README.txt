espad_default_firmware.bin is what "Flash Default" flashes from the OTA
screen or Settings > OTA tab.

It is the app-only OTA image produced by firmware/build-firmware.sh from
the source in firmware/ (v25 as of this commit). Running that script
copies the new build here automatically, so after changing the firmware,
run it, commit this file, and rebuild the app.
