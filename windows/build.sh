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
# raise BUILD for every release: installed copies with a lower number stop working until they update
BUILD=2
NAME=1.1
SITE=${SITE:-https://mirrorlink-pr0z.onrender.com}
BUILT=$(TZ=Asia/Kolkata date '+%-d %b %Y, %H:%M IST')
KEY=${UPDATE_KEY:-$HOME/keys/mirrorlink-update.key}   # keep it: updates must be signed with the same key
PUB=$(go run tools/sign.go public "$KEY")
GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -trimpath -ldflags="-s -w -X main.build=$BUILD -X main.version=$NAME -X 'main.built=$BUILT' -X main.site=$SITE -X main.updateKey=$PUB" -o dist/MirrorLink.exe .
makensis -V2 -DVERSION=$NAME installer.nsi
cp dist/MirrorLink-Offline-Setup.exe ../public/
SUM=$(sha256sum dist/MirrorLink-Offline-Setup.exe | cut -d' ' -f1)
python3 ../tools/version.py windows "code=$BUILD" "name=$NAME" "date=$BUILT" "sha256=$SUM" "signature=$(go run tools/sign.go sign "$KEY" "mirrorlink-windows:$BUILD:$SUM")"
