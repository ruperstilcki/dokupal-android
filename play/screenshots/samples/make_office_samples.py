"""Writes flat ODF sources for the store screenshots; LibreOffice converts them to .xlsx/.docx/.pptx."""
import pathlib
import sys

out = pathlib.Path(sys.argv[1])

NS = '''xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
 xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
 xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
 xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
 xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
 xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
 xmlns:xlink="http://www.w3.org/1999/xlink"
 xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
 xmlns:number="urn:oasis:names:tc:opendocument:xmlns:datastyle:1.0"
 xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0"
 xmlns:of="urn:oasis:names:tc:opendocument:xmlns:of:1.2"
 office:version="1.3"'''

# ------------------------------------------------------------------ spreadsheet
rows = [
    ("Flights", 680, 642),
    ("Hotel", 750, 790),
    ("Car", 210, 195),
    ("Museums", 90, 84),
    ("Dining", 400, 436),
    ("Food", 120, 98),
    ("Boat tour", 110, 110),
    ("Gifts", 80, 65),
]

def money(v=None, formula=None, style="money"):
    f = f' table:formula="of:={formula}"' if formula else ""
    val = f' office:value="{v}"' if v is not None else ""
    return f'<table:table-cell table:style-name="{style}" office:value-type="currency" office:currency="USD"{val}{f}/>'

def text(t, style="txt"):
    return f'<table:table-cell table:style-name="{style}" office:value-type="string"><text:p>{t}</text:p></table:table-cell>'

body = ['<table:table-row table:style-name="row">' + "".join(text(h, "head") for h in ("Item", "Planned", "Actual", "Left")) + "</table:table-row>"]
for i, (item, plan, act) in enumerate(rows, start=2):
    body.append('<table:table-row table:style-name="row">' + text(item) + money(plan) + money(act)
                + money(formula=f"[.B{i}]-[.C{i}]") + "</table:table-row>")
last = len(rows) + 1
body.append('<table:table-row table:style-name="row">' + text("Total", "totaltxt")
            + "".join(money(formula=f"SUM([.{c}2:.{c}{last}])", style="total") for c in "BCD") + "</table:table-row>")
body.append('<table:table-row table:style-name="row">' + text("Per day") + text("") +
            money(formula=f"[.C{last + 1}]/7") + "</table:table-row>")

fods = f'''<?xml version="1.0" encoding="UTF-8"?>
<office:document {NS} office:mimetype="application/vnd.oasis.opendocument.spreadsheet">
 <office:styles>
  <number:currency-style style:name="USD"><number:currency-symbol number:language="en" number:country="US">$</number:currency-symbol><number:number number:decimal-places="0" number:min-integer-digits="1" number:grouping="true"/></number:currency-style>
 </office:styles>
 <office:automatic-styles>
  <style:style style:name="colA" style:family="table-column"><style:table-column-properties style:column-width="2.2cm"/></style:style>
  <style:style style:name="colB" style:family="table-column"><style:table-column-properties style:column-width="2.6cm"/></style:style>
  <style:style style:name="colN" style:family="table-column"><style:table-column-properties style:column-width="2.2cm"/></style:style>
  <style:style style:name="row" style:family="table-row"><style:table-row-properties style:row-height="0.62cm"/></style:style>
  <style:style style:name="head" style:family="table-cell"><style:table-cell-properties fo:background-color="#1E6B52"/><style:text-properties fo:font-weight="bold" fo:color="#FFFFFF"/></style:style>
  <style:style style:name="txt" style:family="table-cell"/>
  <style:style style:name="money" style:family="table-cell" style:data-style-name="USD"/>
  <style:style style:name="totaltxt" style:family="table-cell"><style:table-cell-properties fo:background-color="#E3F1EB"/><style:text-properties fo:font-weight="bold"/></style:style>
  <style:style style:name="total" style:family="table-cell" style:data-style-name="USD"><style:table-cell-properties fo:background-color="#E3F1EB"/><style:text-properties fo:font-weight="bold"/></style:style>
 </office:automatic-styles>
 <office:body>
  <office:spreadsheet>
   <table:table table:name="Budget">
    <table:table-column table:style-name="colA"/>
    <table:table-column table:style-name="colN" table:number-columns-repeated="3"/>
    {"".join(body)}
   </table:table>
   <table:table table:name="Packing list">
    <table:table-column table:style-name="colA"/><table:table-column table:style-name="colB"/>
    <table:table-row>{text("Item", "head")}{text("Packed", "head")}</table:table-row>
    {"".join(f'<table:table-row>{text(a)}{text(b)}</table:table-row>' for a, b in [("Passport", "yes"), ("Charger", "yes"), ("Sunscreen", "no"), ("Hiking shoes", "yes"), ("Rain jacket", "no")])}
   </table:table>
  </office:spreadsheet>
 </office:body>
</office:document>
'''
(out / "Trip budget.fods").write_text(fods, encoding="utf-8")

# ------------------------------------------------------------------ text document
fodt = f'''<?xml version="1.0" encoding="UTF-8"?>
<office:document {NS} office:mimetype="application/vnd.oasis.opendocument.text">
 <office:styles>
  <style:style style:name="Standard" style:family="paragraph">
   <style:paragraph-properties fo:margin-bottom="0.22cm" fo:line-height="135%"/>
   <style:text-properties style:font-name="Carlito" fo:font-family="Carlito" fo:font-size="11pt" fo:color="#262626"/>
  </style:style>
  <style:style style:name="Title" style:family="paragraph" style:parent-style-name="Standard">
   <style:paragraph-properties fo:margin-bottom="0.1cm"/>
   <style:text-properties fo:font-size="26pt" fo:font-weight="bold" fo:color="#5B3FA8"/>
  </style:style>
  <style:style style:name="Subtitle" style:family="paragraph" style:parent-style-name="Standard">
   <style:paragraph-properties fo:margin-bottom="0.5cm"/>
   <style:text-properties fo:font-size="13pt" fo:color="#7A7A8C"/>
  </style:style>
  <style:style style:name="Heading_20_1" style:display-name="Heading 1" style:family="paragraph" style:parent-style-name="Standard" style:default-outline-level="1">
   <style:paragraph-properties fo:margin-top="0.45cm" fo:margin-bottom="0.15cm"/>
   <style:text-properties fo:font-size="16pt" fo:font-weight="bold" fo:color="#5B3FA8"/>
  </style:style>
 </office:styles>
 <office:automatic-styles>
  <style:style style:name="T1" style:family="table"><style:table-properties style:width="16cm" table:align="left"/></style:style>
  <style:style style:name="TH" style:family="table-cell"><style:table-cell-properties fo:background-color="#5B3FA8" fo:padding="0.12cm" fo:border="none"/></style:style>
  <style:style style:name="TD" style:family="table-cell"><style:table-cell-properties fo:padding="0.12cm" fo:border-bottom="0.5pt solid #D7D1EA" fo:border-top="none" fo:border-left="none" fo:border-right="none"/></style:style>
  <style:style style:name="PH" style:family="paragraph" style:parent-style-name="Standard"><style:paragraph-properties fo:margin-bottom="0cm"/><style:text-properties fo:color="#FFFFFF" fo:font-weight="bold"/></style:style>
  <style:style style:name="PT" style:family="paragraph" style:parent-style-name="Standard"><style:paragraph-properties fo:margin-bottom="0cm"/></style:style>
  <style:style style:name="B" style:family="text"><style:text-properties fo:font-weight="bold"/></style:style>
  <text:list-style style:name="L1"><text:list-level-style-bullet text:level="1" text:bullet-char="•"><style:list-level-properties text:list-level-position-and-space-mode="label-alignment"><style:list-level-label-alignment text:label-followed-by="listtab" text:list-tab-stop-position="0.8cm" fo:text-indent="-0.5cm" fo:margin-left="0.8cm"/></style:list-level-properties><style:text-properties fo:color="#5B3FA8"/></text:list-level-style-bullet></text:list-style>
 </office:automatic-styles>
 <office:body>
  <office:text>
   <text:p text:style-name="Title">Community Garden Project</text:p>
   <text:p text:style-name="Subtitle">Proposal for the Riverside neighbourhood council · April 2026</text:p>
   <text:h text:style-name="Heading_20_1" text:outline-level="1">Summary</text:h>
   <text:p text:style-name="Standard">We propose to turn the empty lot behind the public library into a <text:span text:style-name="B">community garden</text:span> with 40 raised beds, a small orchard and a shaded meeting area. The garden will be run by volunteers and open to every resident of the neighbourhood.</text:p>
   <text:h text:style-name="Heading_20_1" text:outline-level="1">Goals</text:h>
   <text:list text:style-name="L1">
    <text:list-item><text:p text:style-name="Standard">Give families without a yard a place to grow their own vegetables</text:p></text:list-item>
    <text:list-item><text:p text:style-name="Standard">Offer weekly gardening lessons for children and seniors</text:p></text:list-item>
    <text:list-item><text:p text:style-name="Standard">Collect rainwater and compost food waste from local cafés</text:p></text:list-item>
   </text:list>
   <text:h text:style-name="Heading_20_1" text:outline-level="1">Timeline and costs</text:h>
   <table:table table:style-name="T1">
    <table:table-column/><table:table-column/><table:table-column/>
    <table:table-row><table:table-cell table:style-name="TH"><text:p text:style-name="PH">Phase</text:p></table:table-cell><table:table-cell table:style-name="TH"><text:p text:style-name="PH">When</text:p></table:table-cell><table:table-cell table:style-name="TH"><text:p text:style-name="PH">Cost</text:p></table:table-cell></table:table-row>
    <table:table-row><table:table-cell table:style-name="TD"><text:p text:style-name="PT">Clear the lot, test the soil</text:p></table:table-cell><table:table-cell table:style-name="TD"><text:p text:style-name="PT">May</text:p></table:table-cell><table:table-cell table:style-name="TD"><text:p text:style-name="PT">$2,400</text:p></table:table-cell></table:table-row>
    <table:table-row><table:table-cell table:style-name="TD"><text:p text:style-name="PT">Build raised beds and paths</text:p></table:table-cell><table:table-cell table:style-name="TD"><text:p text:style-name="PT">June</text:p></table:table-cell><table:table-cell table:style-name="TD"><text:p text:style-name="PT">$6,800</text:p></table:table-cell></table:table-row>
    <table:table-row><table:table-cell table:style-name="TD"><text:p text:style-name="PT">Plant the orchard</text:p></table:table-cell><table:table-cell table:style-name="TD"><text:p text:style-name="PT">September</text:p></table:table-cell><table:table-cell table:style-name="TD"><text:p text:style-name="PT">$1,900</text:p></table:table-cell></table:table-row>
   </table:table>
   <text:p text:style-name="Standard"/>
   <text:h text:style-name="Heading_20_1" text:outline-level="1">Next steps</text:h>
   <text:p text:style-name="Standard">If the council approves this proposal, we will form a garden committee in May and invite residents to an open planning evening at the library.</text:p>
  </office:text>
 </office:body>
</office:document>
'''
(out / "Garden proposal.fodt").write_text(fodt, encoding="utf-8")

# ------------------------------------------------------------------ presentation
# Formatting sits on the paragraphs and text spans: LibreOffice's .pptx export keeps those,
# but not formatting set through presentation styles.
def tstyle(name, size, color, bold=True):
    weight = "bold" if bold else "normal"
    return (f'<style:style style:name="{name}" style:family="text"><style:text-properties fo:font-size="{size}" '
            f'fo:font-weight="{weight}" fo:color="{color}" fo:font-family="Carlito"/></style:style>')

def para(text_, pstyle, tstyle_):
    return f'<text:p text:style-name="{pstyle}"><text:span text:style-name="{tstyle_}">{text_}</text:span></text:p>'

def stat(x, value, label, style):
    return (f'<draw:custom-shape draw:style-name="{style}" svg:x="{x}cm" svg:y="5cm" svg:width="7.4cm" svg:height="5.2cm">'
            f'{para(value, "Pc", "Tbig")}{para(label, "Pc", "Tlbl")}'
            f'<draw:enhanced-geometry svg:viewBox="0 0 21600 21600" draw:type="round-rectangle" draw:modifiers="1800"/></draw:custom-shape>')

def box(name, fill):
    return (f'<style:style style:name="{name}" style:family="graphic" style:parent-style-name="standard"><style:graphic-properties draw:fill="solid" '
            f'draw:fill-color="{fill}" draw:stroke="none" draw:textarea-vertical-align="middle" draw:textarea-horizontal-align="center" draw:auto-grow-height="false" draw:auto-grow-width="false" fo:min-height="5.2cm"/></style:style>')

def frame(cls, x, y, w, h, content):
    return (f'<draw:frame presentation:style-name="pr" presentation:class="{cls}" svg:x="{x}cm" svg:y="{y}cm" svg:width="{w}cm" svg:height="{h}cm">'
            f'<draw:text-box>{content}</draw:text-box></draw:frame>')

bullets = "".join(f'<text:list-item>{para(t, "Pl", "Tbody")}</text:list-item>' for t in [
    "A second stage for live music by the river",
    "Cooking workshops for kids every afternoon",
    "Reusable plates and free water refill points",
    "Shuttle bus from the train station",
])

fodp = f'''<?xml version="1.0" encoding="UTF-8"?>
<office:document {NS} office:mimetype="application/vnd.oasis.opendocument.presentation">
 <office:styles>
  <style:style style:name="standard" style:family="graphic"><style:graphic-properties draw:stroke="none" draw:fill="none"/><style:text-properties fo:font-size="18pt" fo:font-family="Carlito"/></style:style>
 </office:styles>
 <office:automatic-styles>
  <style:page-layout style:name="PM1"><style:page-layout-properties fo:page-width="28cm" fo:page-height="15.75cm" style:print-orientation="landscape"/></style:page-layout>
  <style:style style:name="dpWhite" style:family="drawing-page"><style:drawing-page-properties draw:fill="solid" draw:fill-color="#FFFFFF" presentation:background-visible="true"/></style:style>
  <style:style style:name="dpDark" style:family="drawing-page"><style:drawing-page-properties draw:fill="solid" draw:fill-color="#C2410C"/></style:style>
  <style:style style:name="pr" style:family="presentation"><style:graphic-properties draw:fill="none" draw:stroke="none"/></style:style>
  <style:style style:name="Pc" style:family="paragraph"><style:paragraph-properties fo:text-align="center"/></style:style>
  <style:style style:name="Pl" style:family="paragraph"><style:paragraph-properties fo:text-align="start" fo:margin-bottom="0.25cm"/></style:style>
  {tstyle("Ttitle", "48pt", "#FFFFFF")}{tstyle("Tsub", "22pt", "#FFE4D2", bold=False)}
  {tstyle("Th", "34pt", "#C2410C")}{tstyle("Tbody", "22pt", "#333333", bold=False)}
  {tstyle("Tbig", "40pt", "#FFFFFF")}{tstyle("Tlbl", "18pt", "#FFFFFF", bold=False)}
  {box("b1", "#C2410C")}{box("b2", "#EA7A2B")}{box("b3", "#F2A541")}
  <style:style style:name="band" style:family="graphic" style:parent-style-name="standard"><style:graphic-properties draw:fill="solid" draw:fill-color="#9A3412" draw:stroke="none"/></style:style>
  <text:list-style style:name="LB"><text:list-level-style-bullet text:level="1" text:bullet-char="●"><style:list-level-properties text:space-before="0.3cm" text:min-label-width="0.9cm"/><style:text-properties fo:color="#C2410C"/></text:list-level-style-bullet></text:list-style>
 </office:automatic-styles>
 <office:master-styles>
  <style:master-page style:name="Default" style:page-layout-name="PM1" draw:style-name="dpWhite"/>
 </office:master-styles>
 <office:body>
  <office:presentation>
   <draw:page draw:name="Title" draw:style-name="dpDark" draw:master-page-name="Default">
    <draw:rect draw:style-name="band" svg:x="0cm" svg:y="11.5cm" svg:width="28cm" svg:height="4.25cm"/>
    {frame("title", 2, 4, 24, 3, para("Autumn Food Festival", "Pc", "Ttitle"))}
    {frame("subtitle", 2, 7.4, 24, 2, para("Plan for the organizing team · October 2026", "Pc", "Tsub"))}
   </draw:page>
   <draw:page draw:name="Numbers" draw:style-name="dpWhite" draw:master-page-name="Default">
    {frame("title", 1.5, 1, 25, 2.2, para("Last year in numbers", "Pl", "Th"))}
    {stat("1.5", "12,000", "visitors", "b1")}{stat("10.3", "46", "food stands", "b2")}{stat("19.1", "4.8 ★", "visitor rating", "b3")}
   </draw:page>
   <draw:page draw:name="Plan" draw:style-name="dpWhite" draw:master-page-name="Default">
    {frame("title", 1.5, 1, 25, 2.2, para("What is new this year", "Pl", "Th"))}
    {frame("outline", 1.5, 3.8, 25, 10, f'<text:list text:style-name="LB">{bullets}</text:list>')}
   </draw:page>
  </office:presentation>
 </office:body>
</office:document>
'''
(out / "Food festival.fodp").write_text(fodp, encoding="utf-8")
print("ok")
