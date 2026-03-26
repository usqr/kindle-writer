#!/bin/bash
# Kindle Writer — Termux setup script
# Run this on your Android phone in Termux
#
# Setup:
#   1. Install Termux from F-Droid (not Play Store — it's outdated there)
#   2. Open Termux and run:
#        pkg update && pkg install python
#        curl -O https://YOUR_URL/kindle_writer.py   # or copy the file
#        bash setup_termux.sh
#
# Usage:
#   1. Turn on phone hotspot (or connect phone + Kindle to same WiFi)
#   2. Pair your BT keyboard with the Android phone
#   3. Run: python kindle_writer.py
#   4. Open the /keyboard URL in Chrome on your phone
#   5. On Kindle browser, go to the /writer URL shown in terminal
#   6. Tap the editor area in Chrome, then type on your BT keyboard!

set -e

echo "=== Kindle Writer — Termux Setup ==="
echo ""

# Ensure Python is installed
if ! command -v python &> /dev/null; then
    echo "Installing Python..."
    pkg install -y python
fi

# Create working directory
mkdir -p ~/kindle-writer
cp kindle_writer.py ~/kindle-writer/ 2>/dev/null || true

# Allow Termux to acquire wakelock (keeps server alive when screen off)
echo ""
echo "Requesting wakelock permission (keeps server running)..."
termux-wake-lock 2>/dev/null || echo "(Install termux-api for wakelock: pkg install termux-api)"

echo ""
echo "Setup complete!"
echo ""
echo "To start writing:"
echo "  cd ~/kindle-writer"
echo "  python kindle_writer.py"
echo ""
echo "Then open the URLs shown in your phone browser and Kindle browser."
