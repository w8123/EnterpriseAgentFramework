"""One local request per process. Paths are owned by Document Service, never the request."""
import base64
import ctypes as ct
import hashlib
import io
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
from contextlib import closing

import pdfluent
import pypdfium2 as pdf
import pypdfium2.raw as raw
from PIL import Image, ImageChops

MAX_BYTES = 8 * 1024 * 1024
# PDFluent may expand compressed object streams. Bound the scratch copy separately.
MAX_INTERMEDIATE_BYTES = 32 * 1024 * 1024
SCALE = 2


class Refused(Exception):
    pass


def require(ok, message):
    if not ok:
        raise Refused(message)


def check_document(path, doc):
    require(path.stat().st_size <= MAX_BYTES, "PDF 超过 8 MiB，请拆分后导入")
    require(0 < len(doc) <= 500, "PDF 应有 1 至 500 页")
    data = path.read_bytes()
    require(data.startswith(b"%PDF-"), "文件内容不是 PDF")
    require(not re.search(rb"/Encrypt\b", data) and raw.FPDF_GetSecurityHandlerRevision(doc) == -1,
            "暂不支持加密 PDF")
    require(not raw.FPDF_GetSignatureCount(doc) and
            not re.search(rb"/ByteRange\s*\[|/FT\s*/Sig\b|/Type\s*/Sig\b", data),
            "此文件含数字签名或签名域，请导入未签署的副本")
    require(not re.search(rb"/(?:JavaScript|Launch|EmbeddedFile|RichMedia|XFA)\b", data),
            "暂不支持带脚本、附件或动态表单的 PDF")


def page_size(page):
    w, h = page.get_size()
    require(1 < w <= 3200 and 1 < h <= 3200 and w * h <= 2400000, "页面尺寸超出预览范围")
    return tuple(int(v) if v.is_integer() else v for v in (round(w, 2), round(h, 2)))


def letters(text):
    require(text.count_chars() <= 24000, "单页文字过多，请拆分后处理")
    for i in range(text.count_chars()):
        u = raw.FPDFText_GetUnicode(text, i)
        if u == 10 or (32 <= u <= 0x10ffff and not 0xd800 <= u <= 0xdfff and u not in (127, 0x200b, 0xfeff)):
            yield i, chr(u)


def extract(doc):
    blocks = []
    total = 0
    for n in range(len(doc)):
        with closing(doc[n]) as p, closing(p.get_textpage()) as text:
            w, h = page_size(p)
            body = "".join(ch for _, ch in letters(text))
            total += len(body)
            require(total <= 900000, "文档文字总量超过限制，请拆分后导入")
            blocks.append(dict(id=f"pdf-{n + 1}", kind="paragraph", text=body, width=w, height=h))
    return blocks


def characters(page):
    w, h = page_size(page)
    require(page.get_rotation() == 0, "旋转页仅支持查看，不能改字")
    buf = ct.create_string_buffer(512)
    flags = ct.c_int()
    mat = raw.FS_MATRIX()
    x, y = ct.c_double(), ct.c_double()
    result = []
    units = 0
    with closing(page.get_textpage()) as text:
        for i, ch in letters(text):
            length = 2 if ord(ch) > 65535 else 1
            start, units = units, units + length
            if ch == "\n":
                continue
            l, b, r, a = text.get_charbox(i, loose=True)
            if not (l < r and b < a and a - b < 180):
                l, b, r, a = text.get_charbox(i)
            if not (l < r and b < a):
                continue
            if not raw.FPDFText_GetCharOrigin(text, i, ct.byref(x), ct.byref(y)):
                continue
            raw.FPDFText_GetMatrix(text, i, ct.byref(mat))
            size = raw.FPDFText_GetFontSize(text, i) * math.hypot(mat.c, mat.d)
            buf.value = b""
            raw.FPDFText_GetFontInfo(text, i, buf, 512, ct.byref(flags))
            name = re.sub(r"^[A-Z]{6}\+", "", buf.value.decode("utf8", "replace")).replace(",Regular", "")
            result.append([start, start + length, *(round(v, 2) for v in (l, h-a, r, h-b, size)),
                           name[:96], round(x.value, 2), round(h-y.value, 2),
                           abs(mat.b) < 0.001 and abs(mat.c) < 0.001 and mat.a > 0 and mat.d > 0])
    return result


def raster(page):
    page_size(page)
    with closing(page.render(scale=SCALE)) as bitmap:
        return bitmap.to_pil().convert("RGB")


def encode(image):
    out = io.BytesIO()
    image.save(out, format="PNG", compress_level=3)
    return base64.b64encode(out.getvalue()).decode("ascii")


def page_view(page):
    image = raster(page)
    glyphs = characters(page) if not page.get_rotation() else []
    encoded = encode(image)
    require(len(encoded) <= 9 * 1024 * 1024, "此页图像过大，无法显示")
    return dict(image=encoded, glyphs=[g[:8] for g in glyphs], rotated=bool(page.get_rotation()))


def selected(glyphs, start, end):
    group = [g for g in glyphs if g[0] >= start and g[1] <= end]
    require(group and group[0][0] == start and group[-1][1] == end and
            all(g[10] for g in group) and len({g[7] for g in group}) == 1 and
            all(abs(g[9]-group[0][9]) < 1 and abs(g[6]-group[0][6]) < 0.25 for g in group),
            "请选择同一行、同一字体和字号的横排文字")
    return [min(g[2] for g in group), min(g[3] for g in group),
            max(g[4] for g in group), max(g[5] for g in group)], group[0]


def font_file(family):
    # Only administrator-supplied local fonts. No network or document-controlled font paths.
    custom = os.getenv("REACHAI_PDF_FONT")
    if custom:
        path = Path(custom)
    elif os.name == "nt":
        filename = next((f for name, f in [("fangsong", "simfang.ttf"), ("simsun", "simsun.ttc"),
                                            ("simhei", "simhei.ttf"), ("kaiti", "simkai.ttf")]
                         if name in family.lower()), None)
        if not filename:
            return None
        path = Path(os.environ["SystemRoot"]) / "Fonts" / filename
    else:
        path = Path("/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc")
    if not path.is_file() or path.stat().st_size > 40 * 1024 * 1024:
        return None
    if path.suffix.lower() == ".ttc":
        from fontTools.ttLib import TTFont
        out = io.BytesIO()
        with TTFont(path, fontNumber=0) as font:
            font.save(out)
        return out.getvalue()
    return path.read_bytes()


def write_copy(path, out, number, nth, total, old, new, family):
    def apply(font=None):
        editor = pdfluent.TextEditor(str(path))
        hits = editor.find_text(old, pages=(number, number))
        require(len(hits) == total and hits[nth]["editable"], "此处文字无法唯一定位，请调整选区")
        kwargs = {} if font is None else {"font_fallback": "embed_unicode", "unicode_font": font}
        reply = editor.replace_matches([(hits[nth]["id"], new)], fit="exact", **kwargs)
        require(reply["replacements_applied"] == 1, "内核未写入指定原文")
        editor.save(str(out))
        return reply["results"][0]["font_substituted"]
    try:
        return apply()
    except Refused:
        raise
    except Exception as ex:
        require("font fallback" in str(ex).lower(), "内核不支持此处改写，请缩短选区或拆分修改")
        font = font_file(family)
        require(font, "原字库缺字，请联系管理员配置可嵌入的中文字体")
        try:
            return apply(font)
        except Exception:
            raise Refused("当前字体无法补入所需字符，请更换措辞或字体")


def compact_if_oversize(path):
    # Only compact the rewritten copy. The input, the verified output and storage
    # keep their existing limits. Never resample images or discard page content.
    size = path.stat().st_size
    if size <= MAX_BYTES:
        return
    message = "改写后的 PDF 超过 8 MiB，请拆分后再修改"
    require(size <= MAX_INTERMEDIATE_BYTES, message)
    try:
        import pikepdf
    except ImportError:
        raise Refused("改写后需要压缩 PDF，请联系管理员更新文档服务依赖")
    packed = path.with_suffix(".compact.pdf")
    with pikepdf.Pdf.open(path, attempt_recovery=False) as doc:
        doc.save(packed, object_stream_mode=pikepdf.ObjectStreamMode.generate, compress_streams=True)
    require(packed.stat().st_size <= MAX_BYTES, message)
    packed.replace(path)


def poppler(path, number):
    page = str(number)
    def run(exe, args):
        try:
            return subprocess.run([exe, "-f", page, "-l", page, *args, str(path), "-"],
                                  check=True, timeout=6, stdout=subprocess.PIPE,
                                  stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL).stdout
        except FileNotFoundError:
            raise Refused("缺少 Poppler，无法独立验证 PDF，请联系管理员")
    text = run("pdftotext", ["-raw", "-enc", "UTF-8"]).decode("utf8", "replace")
    # With -singlefile and no output prefix, pdftoppm streams the PNG.
    try:
        pixels = subprocess.run(["pdftoppm", "-f", page, "-l", page, "-r", "144", "-singlefile",
                                 "-png", str(path)], check=True, timeout=6, stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL).stdout
    except FileNotFoundError:
        raise Refused("缺少 Poppler，无法独立验证 PDF，请联系管理员")
    with Image.open(io.BytesIO(pixels)) as img:
        return compact(text), img.convert("RGB")


def compact(text):
    return re.sub(r"[\s\u200b\ufeff]", "", text)


def diff(before, after, region):
    require(before.size == after.size, "保存后页面尺寸变化")
    delta = ImageChops.difference(before, after)
    red, green, blue = delta.split()
    mask = ImageChops.lighter(red, ImageChops.lighter(green, blue))
    l, t, r, b = region
    box = (max(0, int((l-3)*SCALE)), max(0, int((t-3)*SCALE)),
           math.ceil((r+3)*SCALE), math.ceil((b+3)*SCALE))
    require(mask.crop(box).getbbox(), "保存后未检测到原位变化")
    mask.paste(0, box)
    return sum(mask.histogram()[1:])


def layout_check(img, original, rect, glyphs, start, end):
    x, y, right, bottom = rect
    require(x >= 0 and y >= 0 and right <= img.width/SCALE and bottom <= img.height/SCALE, "文字超出页面")
    if right > original[2] + 0.4:
        top = max(0, int((original[1]-7)*SCALE))
        stop = min(img.height, int((original[3]+7)*SCALE))
        band = img.crop((int((original[2]+0.6)*SCALE), top, math.ceil(right*SCALE), stop)).convert("L")
        for col in range(band.width):
            require(sum(band.getpixel((col, row)) < 184 for row in range(band.height)) <= band.height*0.92,
                    "新文字越过表格边线，请缩短内容")
    for row in glyphs:
        if row[0] >= start and row[1] <= end:
            continue
        l, t, r, b = row[2:6]
        if (min(r, right)-max(l, x) > max(0.7, 0.30*(r-l)) and
                min(b, bottom)-max(t, y) > 0.42*min(bottom-y, b-t)):
            raise Refused("新文字与相邻内容重叠，请缩短内容或扩大原文选区")


def edit(path, doc, number, req):
    idx = number-1
    anchor = req["anchor"]
    old, new = anchor["quote"], req["replacement"]
    start, end = anchor["start"], anchor["end"]
    require(isinstance(old, str) and isinstance(new, str) and old.strip() == old and new.strip() == new
            and 0 < len(new) <= 120 and 0 < len(old) <= 120 and compact(old) != compact(new)
            and not re.search(r"[\x00-\x1f\x7f\u200b\u2028\u2029\ufeff]", old + new),
            "请在同一行内替换 1 至 120 字，不能仅修改空白")
    require(type(start) is int and type(end) is int and 0 <= start < end <= 48000
            and anchor["blockId"] == f"pdf-{number}", "选区无效，请重新定位")
    blocks = extract(doc)
    text = blocks[idx]["text"]
    utf = text.encode("utf-16-le")
    require(utf[2*start:2*end] == old.encode("utf-16-le"), "原文已变化，请重新定位")
    offset = len(utf[:2*start].decode("utf-16-le"))
    positions = [m.start() for m in re.finditer(re.escape(old), text)]
    require(offset in positions, "原文存在交叠匹配，请选择更完整的短语")
    nth = positions.index(offset)
    with closing(doc[idx]) as page:
        rect, first = selected(characters(page), start, end)
        before = raster(page)
    out = Path("edited.pdf")
    embedded = write_copy(path, out, number, nth, len(positions), old, new, first[7])
    compact_if_oversize(out)
    expected = text[:offset]+new+text[offset+len(old):]
    new_end = start + len(new.encode("utf-16-le"))//2
    with pdf.PdfDocument(out) as result:
        check_document(out, result)
        require(len(doc) == len(result), "保存后页数发生变化")
        changed = extract(result)
        for i, block in enumerate(changed):
            target = {**blocks[i], "text": expected} if i == idx else blocks[i]
            require(block == target, "保存后回读与预期不符，请调整原文范围")
        with closing(result[idx]) as page:
            glyphs = characters(page)
            new_rect, head = selected(glyphs, start, new_end)
            after = raster(page)
    distance = math.hypot(first[8]-head[8], first[9]-head[9])
    require(distance <= 0.5 and abs(first[6]-head[6]) <= 0.2, "保存后文字起点或字号变化过大")
    layout_check(before, rect, new_rect, glyphs, start, new_end)
    outer = [min(rect[0], new_rect[0]), min(rect[1], new_rect[1]),
             max(rect[2], new_rect[2]), max(rect[3], new_rect[3])]
    outside = diff(before, after, outer)
    ref, pop = poppler(path, number)
    actual, other = poppler(out, number)
    hits = [m.start() for m in re.finditer(re.escape(compact(old)), ref)]
    require(len(hits) == len(positions), "两个阅读器的原文匹配数不同，无法确认位置")
    pos = hits[nth]
    require(actual == ref[:pos]+compact(new)+ref[pos+len(compact(old)):], "独立阅读器回读不符，已停止修改")
    secondary = diff(pop, other, outer)
    require(not outside and not secondary, "检测到选区外的版面也发生变化，已停止修改。请重新选取同一行的完整短语再预览")
    x, y, r, b = outer
    pad = max(28, (180 - r + x)/2)
    area = (max(0, int((x-pad)*SCALE)), max(0, int((y-20)*SCALE)),
            min(before.width, math.ceil((r+pad)*SCALE)), min(before.height, math.ceil((b+20)*SCALE)))
    # Bind the confirmation to the command, source and verified rendering. PDF IDs may be nondeterministic.
    proof = hashlib.sha256(path.read_bytes())
    proof.update(json.dumps([number, start, end, old, new, head], ensure_ascii=False).encode())
    proof.update(after.tobytes())
    return dict(proof=proof.hexdigest(), before=encode(before.crop(area)), after=encode(after.crop(area)),
                font=first[7], resultFont=head[7], size=first[6], resultSize=head[6],
                offset=round(distance, 2), embedded=bool(embedded), page=number,
                text=expected, x=first[8], y=first[9])


def main():
    # Limit the address space of PDF parsers on Linux, in addition to the parent deadline.
    if sys.platform == "linux":
        import resource
        limit = 1536 * 1024 * 1024
        resource.setrlimit(resource.RLIMIT_AS, (limit, limit))
        resource.setrlimit(resource.RLIMIT_FSIZE, (MAX_INTERMEDIATE_BYTES, MAX_INTERMEDIATE_BYTES))
    path = Path("source.pdf")
    req = json.loads(Path("request.json").read_text("utf8"))
    with pdf.PdfDocument(path) as doc:
        check_document(path, doc)
        if req["op"] == "inspect":
            return dict(blocks=extract(doc))
        number = req["page"]
        require(type(number) is int and 1 <= number <= len(doc), "页码超出范围")
        if req["op"] == "page":
            with closing(doc[number-1]) as page:
                return page_view(page)
        require(req["op"] == "edit", "未知 PDF 操作")
        return edit(path, doc, number, req)


if __name__ == "__main__":
    try:
        answer = main()
    except Refused as err:
        answer = {"error": str(err)}
    except Exception:
        answer = {"error": "PDF 解析或核验失败，请检查文件是否完整、未加密且可选取文字"}
    Path("result.json").write_text(json.dumps(answer, ensure_ascii=False, allow_nan=False), encoding="utf8")
