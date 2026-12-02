import sys
import zipfile

src, dex, out = sys.argv[1], sys.argv[2], sys.argv[3]

zin = zipfile.ZipFile(src, "r")
zout = zipfile.ZipFile(out, "w")

STORE = {"resources.arsc"}
for item in zin.infolist():
    data = zin.read(item.filename)
    info = zipfile.ZipInfo(item.filename, item.date_time)
    info.external_attr = item.external_attr
    compress = zipfile.ZIP_STORED if item.filename in STORE else zipfile.ZIP_DEFLATED
    zout.writestr(info, data, compress_type=compress)

with open(dex, "rb") as fh:
    zout.writestr("classes.dex", fh.read(), compress_type=zipfile.ZIP_DEFLATED)

zout.close()
zin.close()
print("packed", out)
