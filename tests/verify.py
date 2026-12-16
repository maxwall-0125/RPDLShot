from PIL import Image,ImageChops
from pathlib import Path
def check(path):
    image=Image.open(path).convert('RGB')
    assert image.size==(2048,2160)
    for key,x,y,w in [('top',424,235,1200),('bottom',544,1216,960)]:
        raw=Image.open(path.with_name(path.stem.rsplit('_',1)[0]+'_'+key+'.png')).convert('RGB')
        assert raw.size==(w,720)
        assert not ImageChops.difference(raw,image.crop((x,y,x+w,y+720))).getbbox()
        assert max(raw.getextrema()[1])>20
    print(path,'PASS')
files=sorted(Path(__import__('sys').argv[1]).glob('DDS_*.png'))
for color in [('玄武黑','Black'),('幻影蓝','Blue'),('冰川白','White')]:
    check([f for f in files if f.stem.endswith(color)][-1])
key=Image.open('app/src/main/assets/key.png').convert('RGB')
for color in [('玄武黑','Black'),('幻影蓝','Blue'),('冰川白','White')]:
    f=[f for f in files if f.stem.endswith(color)][-1]
    result=Image.open(f).convert('RGB')
    errors=[]
    for y in range(30,60):
        for x in range(31,62):
            expected=key.getpixel((x,y))
            actual=result.getpixel((int(1683+(x-46)*1.52),int(1216+(y-44.5)*1.52)))
            errors.extend(abs(a-b) for a,b in zip(expected,actual))
    assert sum(errors)/len(errors)<4
    print(f,'key PASS',sum(errors)/len(errors))

# Compare the five button faces against the source artwork after shell tinting.
for suffix, green in [(('冰川白', 'White'), 234), (('玄武黑', 'Black'), 42), (('幻影蓝', 'Blue'), 89)]:
    shot = Image.open([p for p in files if p.stem.endswith(suffix)][-1]).convert('RGB')
    for name, neutral, sx, sy, x, y, scale in [
        ('left', 60, 50, 44, 268, 1969, 1.45),
        ('left', 60, 118, 44, 364, 1969, 1.45),
        ('center', 54, 76, 38, 1024, 2027, 1.47),
        ('right', 48, 34, 41, 1685, 1969, 1.45),
        ('right', 48, 102, 41, 1781, 1969, 1.45),
    ]:
        source = Image.open('app/src/main/assets/' + name + '.png').convert('RGB')
        errors = []
        for dx in range(-14, 14):
            for dy in range(-14, 14):
                ref = source.getpixel((sx+dx, sy+dy))[1]
                actual = shot.getpixel((int(x+(dx+.5)*scale), int(y+(dy+.5)*scale)))[1]
                errors.append(abs(actual*neutral/green-ref))
        assert sum(errors)/len(errors) < 3, (suffix, name, x)
    print(suffix[1], 'five button faces PASS')
