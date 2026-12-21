import re,pathlib
w=pathlib.Path(__file__).resolve().parent.parent/'app'
t=(w/'web/index.tpl.html').read_text(encoding='utf-8')
out=re.sub(r'/\*@([\w.]+)\*/',lambda m:(w/'web'/m[1]).read_text(encoding='utf-8'),t)
(w/'assets/index.html').write_text(out,encoding='utf-8')
