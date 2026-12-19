"""Deterministic synthetic regression corpus. Never scans the user's documents."""

import json
import random
import zipfile
from pathlib import Path

from docx import Document
from docx.enum.section import WD_ORIENT, WD_SECTION
from docx.enum.text import WD_LINE_SPACING
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Mm, Pt, RGBColor

root = Path(__file__).resolve().parent / ".work" / "input"
root.mkdir(parents=True, exist_ok=True)


def elem(key, **args):
    e = OxmlElement("w:" + key)
    for k, v in args.items():
        e.set(qn("w:" + k), v)
    return e


def write(d, name):
    d.save(root / (name + ".docx"))


def init():
    d = Document()
    s = d.sections[0]
    s.page_height = Mm(297)
    s.page_width = Mm(210)
    s.left_margin = Mm(32)
    s.right_margin = Mm(24)
    st = d.styles["Normal"]
    st.font.size = Pt(12)
    st.font.name = "Times New Roman"
    st.element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
    return d


d = init()
s = d.sections[0]
s.header.paragraphs[0].text = "RC-QA-2026 受控文件测试"
f = s.footer.paragraphs[0]
f.add_run("第 ")
field = elem("fldSimple", instr="PAGE")
f._p.append(field)
f.add_run(" 页")
d.add_heading("工程采购协议（排版样本）", 0)
p = d.add_paragraph()
p.add_run("预付款比例为")
r = p.add_run("40%")
r.bold = True
r.underline = True
r.font.color.rgb = RGBColor.from_string("A21232")
p.add_run("，按到货批次抵扣。")
p = d.add_paragraph()
p._p.append(elem("bookmarkStart", id="17", name="Terms"))
p.add_run("结算条件")
p._p.append(elem("bookmarkEnd", id="17"))
p = d.add_paragraph()
p.add_run("详见")
fld = elem("fldSimple", instr=" REF Terms ")
run = elem("r")
txt = elem("t")
txt.text = "结算条件"
run.append(txt)
fld.append(run)
p._p.append(fld)
d.add_paragraph("现场签收应核对批号。", "List Number")
d.add_paragraph("结算时应核对送货单。", "List Number")
p = d.add_paragraph("交付资料由")
r = p.add_run("材料部")
d.add_comment(r, text="请确认签收部门。", author="测试人员", initials="QA")
p.add_run("存档。")
p = d.add_paragraph()
p.add_run("收件联系人：")
sdt = elem("sdt")
pr = elem("sdtPr")
pr.append(elem("tag", val="Contact"))
sdt.append(pr)
co = elem("sdtContent")
r = elem("r")
tx = elem("t")
tx.text = "联系人甲"
r.append(tx)
co.append(r)
sdt.append(co)
p._p.append(sdt)
p = d.add_paragraph("变更记录：")
d1 = elem("del", id="11", author="审阅人", date="2026-12-01T01:00:00Z")
r = elem("r")
dt = elem("delText")
dt.text = "三日"
r.append(dt)
d1.append(r)
p._p.append(d1)
i = elem("ins", id="12", author="审阅人", date="2026-12-01T01:00:00Z")
r = elem("r")
t = elem("t")
t.text = "五日"
r.append(t)
i.append(r)
p._p.append(i)
t = d.add_table(rows=3, cols=3)
t.style = "Table Grid"
t.cell(0, 0).merge(t.cell(0, 2)).text = "工程量清单"
t.cell(1, 0).merge(t.cell(2, 0)).text = "钢材"
t.cell(1, 1).text = "规格"
t.cell(1, 2).text = "数量"
t.cell(2, 1).text = "螺纹钢"
t.cell(2, 2).text = "200吨"
t.cell(1, 1).paragraphs[0].runs[0].bold = True
t.rows[0]._tr.get_or_add_trPr().append(elem("tblHeader"))
t.cell(2, 1).add_table(rows=1, cols=1).cell(0, 0).text = "内嵌明细X7"
s = d.add_section(WD_SECTION.NEW_PAGE)
s.orientation = WD_ORIENT.LANDSCAPE
s.page_width = Mm(297)
s.page_height = Mm(210)
d.add_heading("附件一　横向验收表", 1)
d.add_paragraph("验收部门：____________")
write(d, "mix")
d = init()
for n in range(100):
    if n == 0:
        tab = d.add_table(rows=0, cols=4)
        tab.style = "Table Grid"
    row = tab.add_row()
    for i, cell in enumerate(row.cells):
        cell.text = ["钢材型号", "到货批次", "抽验数量", "验收记录"][i] + "%03d" % n
    if n == 0:
        row._tr.get_or_add_trPr().append(elem("tblHeader"))
write(d, "rows100")
rng = random.Random(115)
words = "合同物资交付签收质量保障计划每批供应验收记录负责人应当根据条款申请审核采购项目备查具体要求如下分项内容完成时间数量材料部门按照工作流程提交报告"
for name, n, length in [
    ("long600", 600, 180),
    ("long1800", 1800, 100),
    ("many", 2100, 40),
    ("one", 1, 33000),
]:
    d = init()
    for k in range(n):
        d.add_paragraph(
            ("%04d" % (k + 1)) + "款" + "".join(rng.choices(words, k=length - 6)) + "。"
        )
    write(d, name)

d = init()
d.add_paragraph("封面")
sdt = elem("sdt")
pr = elem("sdtPr")
pr.append(elem("tag", val="OrderRef"))
sdt.append(pr)
co = elem("sdtContent")
p = elem("p")
r = elem("r")
tx = elem("t")
tx.text = "单据编号：XT-7777"
r.append(tx)
p.append(r)
co.append(p)
sdt.append(co)
d._element.body.insert(1, sdt)
d.add_paragraph("尾段")
write(d, "blockcc")

rng = random.Random(115)
words = "合同物资交付签收质量保障计划每批供应验收记录负责人应当根据条款申请审核采购项目备查具体要求如下分项内容完成时间数量材料部门按照工作流程提交报告"
for name, n, length in [("wide", 1900, 110)]:
    d = init()
    for k in range(n):
        d.add_paragraph(
            ("%04d" % (k + 1)) + "款" + "".join(rng.choices(words, k=length - 6)) + "。"
        )
    write(d, name)

# Repeat the same content with a different East Asian face.
manifest = {
    p.stem: "宋体"
    for p in (
        root / (name + ".docx")
        for name in [
            "mix",
            "blockcc",
            "many",
            "long600",
            "long1800",
            "rows100",
            "wide",
            "one",
        ]
    )
}
for name in ["many", "long600", "one", "rows100"]:
    with (
        zipfile.ZipFile(root / (name + ".docx")) as source,
        zipfile.ZipFile(root / (name + "cn.docx"), "w", zipfile.ZIP_DEFLATED) as out,
    ):
        for member in source.namelist():
            data = source.read(member)
            if member.startswith("word/") and member.endswith(".xml"):
                data = data.replace("宋体".encode(), "华文宋体".encode())
            out.writestr(member, data)
    manifest[name + "cn"] = "华文宋体"


def create(family, size=12):
    d = init()
    style = d.styles["Normal"]
    style.element.rPr.rFonts.set(qn("w:eastAsia"), family)
    style.font.size = Pt(size)
    return d


def add_case(d, name, family):
    write(d, name)
    manifest[name] = family


def paragraph(d, i):
    return d.add_paragraph(
        f"第{i + 1:03d}条　" + "交付时应逐项核对材料名称、检验记录、数量和规格。"
        "发现差异的，双方应在验收单上记录原因，并注明补正时间。"
        "核对完成后，将原件移交项目资料室归档。"
    )


for prefix, family in [
    ("st", "华文宋体"),
    ("ss", "宋体"),
    ("fs", "仿宋"),
    ("yh", "微软雅黑"),
]:
    for kind in ["small", "large", "double", "exact", "table", "dense"]:
        d = create(family, {"small": 10.5, "large": 14}.get(kind, 12))
        if kind == "table":
            t = d.add_table(rows=0, cols=3)
            t.style = "Table Grid"
            for i in range(72):
                cells = t.add_row().cells
                for j, v in enumerate((f"{i + 1:03d}", "本期结算材料", "已核验")):
                    cells[j].text = v
        elif kind == "dense":
            d.add_paragraph("质量验收记录应当逐项核对并由双方签字留存。" * 290)
        else:
            for i in range(64):
                p = paragraph(d, i)
                if kind == "double":
                    p.paragraph_format.line_spacing = 2.0
                if kind == "exact":
                    p.paragraph_format.line_spacing = Pt(22)
        add_case(d, prefix + "-" + kind, family)

# Independent mixed structures, East Asian grids, explicit pagination and Latin controls.
for kind in [
    "latin",
    "latin-mixed",
    "columns",
    "grid",
    "atleast",
    "keep",
    "breaks",
    "heading",
    "indent",
    "punctuation",
    "numbering",
    "section",
]:
    family = "华文宋体"
    d = create(family)
    sect = d.sections[0]._sectPr
    if kind == "grid":
        grid = sect.find(qn("w:docGrid"))
        grid.set(qn("w:type"), "lines")
        grid.set(qn("w:linePitch"), "480")
    if kind == "columns":
        sect.find(qn("w:cols")).set(qn("w:num"), "2")
    for i in range(56):
        if kind == "breaks" and i and i % 8 == 0:
            d.add_page_break()
        if kind == "heading" and i % 8 == 0:
            d.add_heading("项目交付与管理", 1)
        if kind == "section" and i == 30:
            s = d.add_section(WD_SECTION.NEW_PAGE)
            s.orientation = WD_ORIENT.LANDSCAPE
            s.page_width = Mm(297)
            s.page_height = Mm(210)
        if kind == "latin":
            p = d.add_paragraph(
                f"Article {i + 1}. The parties shall inspect all products on delivery. "
                * 3
            )
        elif kind == "latin-mixed":
            p = d.add_paragraph(
                f"附件 A-{i} 的 DOCX 与 PDF 交付版本须一致，含税金额 12,340.00 元。" * 2
            )
        elif kind == "punctuation":
            p = d.add_paragraph(
                "“收货、签字（复核）和归档”列入《验收清单》，请于交付前确认。" * 4
            )
        else:
            p = paragraph(d, i)
        fmt = p.paragraph_format
        if kind == "numbering":
            p.style = "List Number"
        if kind == "keep":
            fmt.keep_together = True
        if kind == "indent":
            fmt.first_line_indent = Pt(24)
        if kind == "atleast":
            fmt.line_spacing = Pt(21)
            fmt.line_spacing_rule = WD_LINE_SPACING.AT_LEAST
    add_case(d, "case-" + kind, family)
assert len(manifest) == 48
(root.parent / "manifest.json").write_text(
    json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf8"
)
print(f"Created {len(manifest)} synthetic DOCX fixtures.")
