#!/bin/sh -e
# builds MirrorLink-Offline-Setup.exe (needs Go and NSIS; run "npm install" in the project folder first)
cd "$(dirname "$0")"
cp ../public/home.html ../public/index.html ../public/view.html ../public/style.css ../public/secure.js web/
cp ../node_modules/jsqr/dist/jsQR.js web/jsqr.js
cp "$(cd .. && node -p "require.resolve('qrcode-generator')")" web/qr.js
# offline, other devices connect by code: the QR would only point at this computer
sed -i -e 's#<h3>Scan with your phone</h3>#<h3>Your code</h3>#' -e 's#or type this code on the other device#Type this code on the other computer#' \
  -e 's#</head>#<style>\#qr,\#qr + p + p + details,details:has(\#newqr){display:none}</style></head>#' web/index.html
export GOFLAGS=-mod=mod GOPROXY=off   # the one library used is in third_party/
GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o dist/MirrorLink.exe .
makensis -V2 installer.nsi
