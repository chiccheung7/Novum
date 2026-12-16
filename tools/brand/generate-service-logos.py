"""Convert the three self-contained service SVG masters to Android vector paths."""
from pathlib import Path
import xml.etree.ElementTree as ET
from xml.sax.saxutils import quoteattr

ROOT = Path(__file__).resolve().parents[2]
SVG = '{http://www.w3.org/2000/svg}'
ANDROID = 'http://schemas.android.com/apk/res/android'
names = ('emby', 'jellyfin', 'uhdnow')


def color(value):
    assert value.startswith('#') and len(value) == 7, value
    return value.upper()


def main():
    output = ROOT / 'app/src/main/res/drawable'
    for name in names:
        source = ROOT / f'app/src/main/assets/{name}_service_icon.svg'
        svg = ET.parse(source).getroot()
        left, top, width, height = svg.attrib['viewBox'].split()
        assert left == top == '0' and width == height
        gradients = {item.attrib['id']: item for item in svg.iter(SVG + 'linearGradient')}
        paths = list(svg.iter(SVG + 'path'))
        assert paths
        lines = ['<?xml version="1.0" encoding="utf-8"?>',
                 f'<!-- Generated from assets/{source.name} by tools/brand/generate-service-logos.py. -->',
                 f'<vector xmlns:android="{ANDROID}" xmlns:aapt="http://schemas.android.com/aapt"',
                 '    android:width="32dp" android:height="32dp"',
                 f'    android:viewportWidth="{width}" android:viewportHeight="{height}">']
        for path in paths:
            assert set(path.attrib) <= {'id', 'd', 'fill'}, path.attrib
            fill = path.attrib['fill']
            lines.append('    <path android:pathData=' + quoteattr(path.attrib['d']))
            if not fill.startswith('url(#'):
                lines.append(f'        android:fillColor="{color(fill)}" />')
                continue
            gradient = gradients[fill[5:-1]]
            assert gradient.attrib['gradientUnits'] == 'userSpaceOnUse'
            lines.append('        >')
            lines.append('        <aapt:attr name="android:fillColor">')
            lines.append('            <gradient android:type="linear"')
            lines.append('                ' + ' '.join(f'android:{target}="{gradient.attrib[key]}"'
                for key, target in [('x1', 'startX'), ('y1', 'startY'), ('x2', 'endX'), ('y2', 'endY')]) + '>')
            for stop in gradient:
                assert stop.tag == SVG + 'stop'
                style = dict(item.split(':', 1) for item in stop.attrib['style'].split(';') if item)
                assert set(style) == {'stop-color'}
                lines.append(f'                <item android:offset="{stop.attrib["offset"]}" android:color="{color(style["stop-color"])}" />')
            lines.append('            </gradient>')
            lines.append('        </aapt:attr>')
            lines.append('    </path>')
        lines.append('</vector>')
        target = output / f'{name}_service_logo.xml'
        target.write_text('\n'.join(lines) + '\n', encoding='utf-8', newline='\n')
        print(target.relative_to(ROOT))


if __name__ == '__main__':
    main()
