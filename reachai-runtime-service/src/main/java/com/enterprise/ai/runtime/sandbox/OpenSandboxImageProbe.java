package com.enterprise.ai.runtime.sandbox;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

final class OpenSandboxImageProbe {
    private static final String PREFIX = "REACHAI:";
    private static final String BEGIN_MARKER = "REACHAI_PROBE_BEGIN";
    private static final String END_MARKER = "REACHAI_PROBE_END";
    private static final int MAX_VERSION_LENGTH = 128, MAX_ENTRIES = 64;
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");

    static final String COMMAND = """
            set +e
            exec </dev/null
            p=".reachai-probe-$$"
            (printf 'ok' > "$p" && [ "$(cat "$p" 2>/dev/null)" = "ok" ]); rc=$?; rm -f "$p"; [ "$rc" -eq 0 ] || exit 1
            printf 'REACHAI_PROBE_BEGIN\\n'
            emit() { [ -n "$2" ] && printf 'REACHAI:%s:%s\\n' "$1" "$(printf '%s\\n' "$2" | head -n 1)"; }
            if sh -c ':' 2>/dev/null; then v=$(sh --version 2>/dev/null | head -n 1); emit shell "${v:-posix}"; fi
            python3 -I - <<'PY' 2>/dev/null
            import importlib, importlib.metadata as md, sys
            print("REACHAI:python:" + sys.version.split()[0])
            for cid, mods, dists in (
                ("openpyxl", ("openpyxl",), ("openpyxl",)), ("pandas", ("pandas",), ("pandas",)),
                ("python-docx", ("docx",), ("python-docx",)), ("python-pptx", ("pptx",), ("python-pptx",)),
                ("matplotlib", ("matplotlib",), ("matplotlib",)), ("pillow", ("PIL",), ("Pillow", "pillow")),
                ("pymupdf", ("pymupdf", "fitz"), ("PyMuPDF", "pymupdf", "fitz")), ("numpy", ("numpy",), ("numpy",)),
            ):
                m, v = None, ""
                for name in mods:
                    try: m = importlib.import_module(name); break
                    except Exception: pass
                if m is None: continue
                for d in dists:
                    try: v = md.version(d) or ""
                    except Exception: pass
                    if v: break
                print("REACHAI:" + cid + ":" + (v or str(getattr(m, "__version__", "") or "installed")))
            PY
            node <<'JS' 2>/dev/null
            console.log('REACHAI:node:' + process.version.replace(/^v/, ''));
            const fs = require('fs'), path = require('path');
            for (const p of ['dayjs', 'exceljs', 'sharp', 'lodash']) {
              try {
                require(p); let v = '';
                try { v = require(p + '/package.json').version || ''; } catch (e) {}
                if (!v) try {
                  for (let d = path.dirname(require.resolve(p)), i = 0; i < 8; i++, d = path.dirname(d)) {
                    const f = path.join(d, 'package.json');
                    if (fs.existsSync(f)) { const j = JSON.parse(fs.readFileSync(f, 'utf8')); if (j.name === p && j.version) { v = String(j.version); break; } }
                    if (path.dirname(d) === d) break;
                  }
                } catch (e) {}
                console.log('REACHAI:' + p + ':' + (v || 'installed'));
              } catch (e) {}
            }
            JS
            v=$(libreoffice --version 2>/dev/null) && [ -n "$v" ] || v=$(soffice --version 2>/dev/null) || v=""; emit libreoffice "$v"
            v=$(chromium --version 2>/dev/null) && [ -n "$v" ] || v=$(chromium-browser --version 2>/dev/null) || v=""; emit chromium "$v"
            v=$(ffmpeg -version 2>/dev/null) || v=""; emit ffmpeg "$v"
            v=$(tesseract --version 2>&1) || v=""; emit tesseract "$v"
            v=$(dpkg-query -W -f='${Status}|${Version}' fonts-noto-cjk 2>/dev/null) || v=""
            case "$v" in
              "install ok installed|"*) v=${v#install ok installed|}; emit noto-cjk "${v:-installed}" ;;
              *) emit noto-cjk "$(fc-list : family 2>/dev/null | grep -i 'Noto.*CJK' | head -n 1)" ;;
            esac
            printf 'REACHAI_PROBE_END\\n'
            """;

    private OpenSandboxImageProbe() {}

    static Map<String, String> parse(String stdout) throws IOException {
        if (stdout == null) throw new IOException("Missing OpenSandbox probe output");
        boolean began = false, ended = false;
        Map<String, String> detected = new LinkedHashMap<>();
        for (String line : stdout.split("\\R")) {
            if (!began) { if (BEGIN_MARKER.equals(line)) began = true; continue; }
            if (END_MARKER.equals(line)) { ended = true; break; }
            if (!line.startsWith(PREFIX) || detected.size() >= MAX_ENTRIES) continue;
            int sep = line.indexOf(':', PREFIX.length());
            if (sep <= PREFIX.length()) continue;
            String id = line.substring(PREFIX.length(), sep);
            String ver = sanitizeVersion(line.substring(sep + 1));
            if (ID_PATTERN.matcher(id).matches() && !ver.isEmpty()) detected.putIfAbsent(id, ver);
        }
        if (!began || !ended) throw new IOException("Incomplete OpenSandbox probe output");
        return Collections.unmodifiableMap(detected);
    }

    private static String sanitizeVersion(String raw) {
        StringBuilder out = new StringBuilder(Math.min(raw.length(), MAX_VERSION_LENGTH));
        boolean space = false;
        for (int i = 0; i < raw.length() && out.length() < MAX_VERSION_LENGTH; i++) {
            char c = raw.charAt(i);
            if (c == '\u001B' && i + 1 < raw.length() && raw.charAt(i + 1) == '[') {
                for (i += 2; i < raw.length() && (raw.charAt(i) < '@' || raw.charAt(i) > '~'); i++) {} continue;
            }
            if (Character.isWhitespace(c)) { space = out.length() > 0; continue; }
            if (Character.isISOControl(c)) continue;
            if (space) { if (out.length() + 1 >= MAX_VERSION_LENGTH) break; out.append(' '); space = false; }
            out.append(c);
        }
        return out.toString();
    }
}
