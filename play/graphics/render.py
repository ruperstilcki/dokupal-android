"""Renders the Play Store graphics with headless Chromium:
  listing/en-US/images/icon.png              512 x 512, from graphics/icon.svg
  listing/en-US/images/featureGraphic.png    1024 x 500
  listing/en-US/images/phoneScreenshots/N.png 1080 x 1920, framed screenshots from screenshots/raw/
The app name comes from app/src/main/res/values/strings.xml, so a rename only needs a re-run:
  python3 play/graphics/render.py
"""
import html
import pathlib
import re
import shutil
import subprocess
import tempfile

PLAY = pathlib.Path(__file__).resolve().parent.parent
ROOT = PLAY.parent
OUT = PLAY / "listing" / "en-US" / "images"
RAW = PLAY / "screenshots" / "raw"

# (raw screenshot, headline, subline) in store order.
SHOTS = [
    ("viewer", "Read PDFs smoothly", "Search, bookmarks and night reading"),
    ("tools", "All the PDF tools you need", "Scan, compress, protect, OCR and more"),
    ("sign", "Sign and annotate", "Highlight, write or add your signature"),
    ("edit", "Edit Excel sheets", "Totals update as you type"),
    ("word", "Open Word documents", "Plus OpenDocument, CSV and text files"),
    ("slides", "View PowerPoint slides", "Clear and sharp on your phone"),
    ("organize", "Organize pages", "Reorder, rotate, merge and split"),
    ("files", "All documents in one place", "Private: files never leave your phone"),
]

FONT = "Lato, 'DejaVu Sans', sans-serif"
CHROMIUM = shutil.which("chromium") or shutil.which("chromium-browser") or shutil.which("google-chrome")


def app_name() -> str:
    strings = (ROOT / "app/src/main/res/values/strings.xml").read_text(encoding="utf-8")
    return html.unescape(re.search(r'<string name="app_name">(.*?)</string>', strings).group(1))


def render(page: str, width: int, height: int, target: pathlib.Path) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    # Snap Chromium can't read /tmp, so the work files live next to this script.
    with tempfile.TemporaryDirectory(dir=PLAY / "graphics") as tmp:
        src = pathlib.Path(tmp) / "page.html"
        src.write_text(page, encoding="utf-8")
        subprocess.run([CHROMIUM, "--headless", "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=1",
                        f"--window-size={width},{height}", f"--screenshot={target}", src.as_uri()],
                       check=True, capture_output=True, timeout=120)
    print("wrote", target.relative_to(PLAY))


def icon() -> None:
    svg = (PLAY / "graphics/icon.svg").read_text(encoding="utf-8")
    render(f"<html><body style='margin:0'>{svg}</body></html>", 512, 512, OUT / "icon.png")


def feature_graphic(name: str) -> None:
    icon_svg = (PLAY / "graphics/icon.svg").read_text(encoding="utf-8").replace('width="512" height="512"', 'width="148" height="148"')
    page = f"""<html><head><style>
body {{ margin:0; width:1024px; height:500px; overflow:hidden; font-family:{FONT};
  background: radial-gradient(circle at 85% 20%, #6d8fe6 0%, rgba(109,143,230,0) 45%), linear-gradient(135deg, #3f63c2 0%, #22408c 100%); color:#fff; position:relative; }}
.icon {{ position:absolute; left:64px; top:96px; width:148px; height:148px; border-radius:34px; overflow:hidden; box-shadow:0 12px 30px rgba(0,0,0,.28); }}
h1 {{ position:absolute; left:64px; top:262px; margin:0; font-size:64px; font-weight:900; letter-spacing:-.5px; }}
p {{ position:absolute; left:66px; top:348px; margin:0; font-size:26px; line-height:1.35; opacity:.92; width:520px; }}
.phone {{ position:absolute; left:640px; top:46px; width:300px; height:666px; border-radius:40px; background:#111318;
  padding:10px; box-shadow:0 24px 60px rgba(0,0,0,.4); transform:rotate(8deg); }}
.phone img {{ width:100%; height:100%; border-radius:31px; object-fit:cover; object-position:top; display:block; }}
</style></head><body>
<div class="icon">{icon_svg}</div>
<h1>{html.escape(name)}</h1>
<p>PDF, Word, Excel and PowerPoint.<br>Offline, private, no ads.</p>
<div class="phone"><img src="{(RAW / 'viewer.png').as_uri()}"></div>
</body></html>"""
    # Rendered with alpha-free background, as Play requires for the feature graphic.
    render(page, 1024, 500, OUT / "featureGraphic.png")


def screenshots() -> None:
    folder = OUT / "phoneScreenshots"
    if folder.exists():
        for old in folder.glob("*.png"):
            old.unlink()
    for i, (raw, headline, subline) in enumerate(SHOTS, start=1):
        page = f"""<html><head><style>
body {{ margin:0; width:1080px; height:1920px; overflow:hidden; font-family:{FONT};
  background: linear-gradient(180deg, #e8edfc 0%, #d4defa 100%); position:relative; }}
.text {{ position:absolute; top:118px; left:60px; right:60px; text-align:center; color:#14224a; }}
h1 {{ margin:0; font-size:76px; font-weight:900; letter-spacing:-1px; line-height:1.08; }}
p {{ margin:24px 0 0; font-size:40px; color:#3d4b73; }}
.phone {{ position:absolute; top:430px; left:50%; width:780px; height:1733px; margin-left:-405px;
  border-radius:78px; background:#16181d; padding:15px; box-shadow:0 40px 90px rgba(28,45,100,.35); }}
.phone img {{ width:100%; height:100%; border-radius:64px; display:block; }}
</style></head><body>
<div class="text"><h1>{html.escape(headline)}</h1><p>{html.escape(subline)}</p></div>
<div class="phone"><img src="{(RAW / (raw + '.png')).as_uri()}"></div>
</body></html>"""
        render(page, 1080, 1920, folder / f"{i}_en-US.png")


if __name__ == "__main__":
    name = app_name()
    icon()
    feature_graphic(name)
    screenshots()
