@echo off
title SubLab v2.0 - Push Update to GitHub (CMD)
echo ========================================================
echo   SubLab v2.0 (Real 3D + PCM DSP + PWLE) - GitHub Push
echo ========================================================
echo.
git pull origin main --rebase 2>nul
git add .
git commit -m "SubLab v2.0: True 3D OpenGL ES Subwoofer, Real PCM Bass DSP, Android 16 PWLE Haptics & Persistent Settings"
git push -u origin main
echo.
echo ========================================================
echo   DONE! Open GitHub -> Actions tab to download your APK!
echo ========================================================
pause
