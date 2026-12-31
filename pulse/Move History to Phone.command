#!/bin/zsh
cd "${0:A:h}" || exit 1
print 'Move BodyReadout history to your phone'
print
print '1. Connect both devices to the same private Wi-Fi.'
print '2. Finish recordings and let the phone and watch finish sending data to this Mac.'
print '3. Save any edits in the dashboard. The guide will ask BodyReadout and its dashboard to quit.'
print '4. On the phone, open Today → Set up phone server. Wait to scan until the QR image opens.'
print
caffeinate -i ../.venv/bin/python -Bu phone_link.py migrate
read -r '?Press Return to close. '
