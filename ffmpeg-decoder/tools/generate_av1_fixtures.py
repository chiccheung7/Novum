# Copyright 2026 Novum contributors. Dedicated to the public domain under CC0-1.0.
"""Reproduce the tiny self-authored AV1 fixtures with a SHA-pinned Windows encoder.

Only Python standard-library modules are required. The downloaded tool stays in .gradle.
"""
import argparse
from pathlib import Path
repo=Path(__file__).resolve().parents[2]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--cache-dir',default=str(repo/'.gradle/av1-fixtures'))
parser.add_argument('--output-dir',default=str(repo/'ffmpeg-decoder/decoder/src/androidTest/assets/av1'))
cli_options=parser.parse_args()

from pathlib import Path
import hashlib, json, subprocess, urllib.request, zipfile
root=Path(cli_options.cache_dir).resolve()
root.mkdir(parents=True,exist_ok=True)
metadata_url='https://pypi.org/pypi/imageio-ffmpeg/0.6.0/json'
metadata_bytes=urllib.request.urlopen(metadata_url,timeout=45).read()
(root/'pypi-imageio-ffmpeg-0.6.0.json').write_bytes(metadata_bytes)
meta=json.loads(metadata_bytes)
filename='imageio_ffmpeg-0.6.0-py3-none-win_amd64.whl'
record=next(x for x in meta['urls'] if x['filename']==filename)
expected='02fa47c83703c37df6bfe4896aab339013f62bf02c5ebf2dce6da56af04ffc0a'
assert record['digests']['sha256']==expected, 'Official metadata differs from reviewed wheel SHA256'
assert not record['yanked']
wheel=root/filename
if not wheel.exists():
    partial=wheel.with_suffix('.whl.part')
    urllib.request.urlretrieve(record['url'],partial)
    assert hashlib.sha256(partial.read_bytes()).hexdigest()==expected, 'Downloaded wheel hash mismatch'
    partial.replace(wheel)
actual=hashlib.sha256(wheel.read_bytes()).hexdigest()
assert actual==expected and wheel.stat().st_size==record['size'], 'Cached wheel verification failed'
with zipfile.ZipFile(wheel) as archive:
    candidates=[x for x in archive.namelist() if x.startswith('imageio_ffmpeg/binaries/') and x.endswith('.exe')]
    assert len(candidates)==1, candidates
    selected=candidates[0]
    output=root/'encoder'/Path(selected).name
    output.parent.mkdir(exist_ok=True)
    output.write_bytes(archive.read(selected))
    license_entries=[x for x in archive.namelist() if 'LICENSE' in x.upper() or x.endswith('binaries/README.md')]
    for index,name in enumerate(license_entries):
        (output.parent/f'license-{index}-{Path(name).name}').write_bytes(archive.read(name))
for name,args in [('version',['-version']),('encoders',['-hide_banner','-encoders']),('libaom-help',['-hide_banner','-h','encoder=libaom-av1'])]:
    result=subprocess.run([str(output),*args],capture_output=True,text=True,encoding='utf-8',errors='replace',check=True)
    (root/f'{name}.txt').write_text(result.stdout+result.stderr,encoding='utf-8')
assert 'libaom-av1' in (root/'encoders.txt').read_text(encoding='utf-8'), 'Reviewed binary has no libaom-av1 encoder'
provenance={'metadata_url':metadata_url,'metadata_sha256':hashlib.sha256(metadata_bytes).hexdigest(),'wheel':record,'verified_wheel_sha256':actual,'executable':str(output),'executable_sha256':hashlib.sha256(output.read_bytes()).hexdigest(),'license_entries':license_entries}
(root/'encoder-provenance.json').write_text(json.dumps(provenance,indent=2),encoding='utf-8')
print(json.dumps({'verified_wheel_sha256':actual,'wheel_size':wheel.stat().st_size,'executable':str(output),'executable_sha256':provenance['executable_sha256'],'libaom_encoder':True,'version':(root/'version.txt').read_text(encoding='utf-8').splitlines()[0]},indent=2))


from pathlib import Path
import hashlib, json, re, struct, subprocess

encoder=root/'encoder'/'ffmpeg-win-x86_64-v7.1.exe'
assert hashlib.sha256(encoder.read_bytes()).hexdigest()=='2ce797a0f88d7f067180338fb227f7b1928ea727bd9a4d7a1d022f7c52af71a3'
frames=8
rate=24
width,height=64,48
commands=[]
def invoke(name,args):
    command=[str(encoder),*args]
    commands.append({'name':name,'argv':command})
    result=subprocess.run(command,capture_output=True,text=True,encoding='utf-8',errors='replace')
    (root/(name+'.log')).write_text(result.stdout+result.stderr,encoding='utf-8')
    if result.returncode: raise RuntimeError(name+': '+result.stderr[-4000:])
    return result
invoke('decoders',['-hide_banner','-decoders'])
assert 'libaom-av1' in (root/'decoders.log').read_text(encoding='utf-8'), 'Pinned-wheel libaom AV1 decoder is required'
def raw_video(bits, subsampling=2):
    result=bytearray()
    for n in range(frames):
        values=([40+8*n,90+5*n,150-3*n,210-7*n], [80+2*n,180-3*n,110+n,145-n], [180-2*n,110+2*n,160-2*n,70+3*n])
        for plane in range(3):
            pw,ph=(width,height) if plane==0 else (width//subsampling,height//subsampling)
            for y in range(ph):
                for x in range(pw):
                    lx=x if plane==0 else subsampling*x
                    ly=y if plane==0 else subsampling*y
                    quadrant=int(lx>=width//2)+2*int(ly>=height//2)
                    base=values[plane][quadrant]
                    if bits==8: result.append(base)
                    else:
                        low=((x+2*y+n)%(1<<(bits-8)) if plane==0 else (x+y+n)%(1<<(bits-8)) if plane==1 else (2*x+y+n)%(1<<(bits-8)))
                        result.extend(struct.pack('<H',base*(1<<(bits-8))+low))
    return bytes(result)
inputs={bits:raw_video(bits) for bits in (8,10,12)}
for bits,data in inputs.items(): (root/f'source-{bits}bit.yuv').write_bytes(data)
specs=[('av1-sdr8',8,'bt709','bt709','bt709'),('av1-sdr10',10,'bt709','bt709','bt709'),('av1-pq10',10,'bt2020nc','bt2020','smpte2084'),('av1-hlg10',10,'bt2020nc','bt2020','arib-std-b67'),('av1-professional12',12,'bt709','bt709','bt709'),('av1-high444',8,'bt709','bt709','bt709'),('av1-ycgco10',10,'ycgco','bt709','bt709')]
fixtures=[]
for name,bits,space,primaries,transfer in specs:
    subsampling=1 if name=='av1-high444' else 2
    pixfmt=('yuv444p' if subsampling==1 else 'yuv420p')+('' if bits==8 else f'{bits}le')
    expected_input=raw_video(bits,subsampling)
    source=root/(f'source-{bits}bit.yuv' if subsampling==2 else f'source-{bits}bit-444.yuv')
    source.write_bytes(expected_input)
    ivf=root/f'{name}.ivf'
    encoding=['-hide_banner','-nostdin','-y','-fflags','+bitexact','-f','rawvideo','-pixel_format',pixfmt,'-video_size',f'{width}x{height}','-framerate',str(rate),'-color_range','tv','-colorspace',space,'-color_primaries',primaries,'-color_trc',transfer,'-chroma_sample_location','left','-i',str(source),'-frames:v',str(frames),'-an','-c:v','libaom-av1','-usage','good','-cpu-used','8','-threads','1','-row-mt','0','-tiles','1x1','-lag-in-frames','0','-g','8','-auto-alt-ref','0','-b:v','0','-crf','0','-aom-params','lossless=1','-pix_fmt',pixfmt,'-color_range','tv','-colorspace',space,'-color_primaries',primaries,'-color_trc',transfer,'-chroma_sample_location','left','-map_metadata','-1','-flags:v','+bitexact','-f','ivf',str(ivf)]
    invoke(name+'-encode',encoding)
    first=ivf.read_bytes()
    # The fixed binary, thread count and no-lag configuration must produce identical bytes.
    invoke(name+'-reproduce',encoding)
    assert ivf.read_bytes()==first, name+' encoding is not reproducible'
    decoded=root/f'{name}-decoded.yuv'
    invoke(name+'-decode',['-hide_banner','-nostdin','-y','-c:v','libaom-av1','-i',str(ivf),'-map','0:v:0','-vsync','0','-pix_fmt',pixfmt,'-f','rawvideo',str(decoded)])
    assert decoded.read_bytes()==expected_input, name+' must round-trip every source sample exactly'
    probe=invoke(name+'-showinfo',['-hide_banner','-nostdin','-c:v','libaom-av1','-i',str(ivf),'-vf','showinfo','-f','null','-']).stderr
    assert f'color_space:{space}' in probe and f'color_primaries:{primaries}' in probe and f'color_trc:{transfer}' in probe, name+' missing encoded color descriptors'
    h=struct.unpack_from('<4sHH4sHHIIII',first,0)
    assert h[0]==b'DKIF' and h[1]==0 and h[2]==32 and h[3]==b'AV01' and h[4:6]==(width,height)
    den,num=h[6],h[7]
    packets=[]; offset=h[2]
    while offset<len(first):
        size,ts=struct.unpack_from('<IQ',first,offset)
        assert size>0 and offset+12+size<=len(first)
        packets.append({'offset':offset+12,'size':size,'timestamp':ts,'pts_us':ts*num*1000000//den,'sha256':hashlib.sha256(first[offset+12:offset+12+size]).hexdigest()})
        offset+=12+size
    assert len(packets)==frames and [x['timestamp'] for x in packets]==list(range(frames))
    assert (den,num)==(rate,1)
    webm=root/f'{name}.webm'
    invoke(name+'-webm',['-hide_banner','-nostdin','-y','-fflags','+bitexact','-i',str(ivf),'-map','0:v:0','-c:v','copy','-map_metadata','-1','-fflags','+bitexact','-f','webm',str(webm)])
    webm_first=webm.read_bytes()
    invoke(name+'-webm-reproduce',['-hide_banner','-nostdin','-y','-fflags','+bitexact','-i',str(ivf),'-map','0:v:0','-c:v','copy','-map_metadata','-1','-fflags','+bitexact','-f','webm',str(webm)])
    assert webm.read_bytes()==webm_first, name+' WebM remux is not reproducible'
    fixtures.append({'name':name,'ivf':str(ivf),'ivf_size':len(first),'ivf_sha256':hashlib.sha256(first).hexdigest(),'webm':str(webm),'webm_size':webm.stat().st_size,'webm_sha256':hashlib.sha256(webm.read_bytes()).hexdigest(),'bits':bits,'pixel_format':pixfmt,'width':width,'height':height,'frame_count':frames,'frame_rate':rate,'color_range':'limited','colorspace':space,'primaries':primaries,'transfer':transfer,'chroma_location':'left','source_sha256':hashlib.sha256(expected_input).hexdigest(),'decoded_sha256':hashlib.sha256(decoded.read_bytes()).hexdigest(),'pixel_round_trip_exact':True,'ivf_timebase':{'num':num,'den':den},'packets':packets,'hdr_rejection_expected':bits==10 and transfer!='bt709','native_profile_rejection_expected':bits==12 or subsampling==1,'native_matrix_rejection_expected':space=='ycgco'})
manifest={'content_origin':'Synthetic pixels authored by this script; no third-party media input.','content_license':'CC0-1.0','generator':'generate_fixtures.py','encoder_provenance':'encoder-provenance.json','decoder':'Pinned-wheel libaom AV1 decoder; same implementation as encoder; Android libdav1d cross-check remains pending','input_formula':{'quadrant':'(lumaX >= width/2 ? 1 : 0) + (lumaY >= height/2 ? 2 : 0)','Y8':'[40+8*n, 90+5*n, 150-3*n, 210-7*n][quadrant]','U8':'[80+2*n, 180-3*n, 110+n, 145-n][quadrant]','V8':'[180-2*n, 110+2*n, 160-2*n, 70+3*n][quadrant]','Y10':'4*Y8+(planeX+2*planeY+n)%4','Y12':'16*Y8+(planeX+2*planeY+n)%16','U10':'4*U8+(planeX+planeY+n)%4','U12':'16*U8+(planeX+planeY+n)%16','V10':'4*V8+(2*planeX+planeY+n)%4','V12':'16*V8+(2*planeX+planeY+n)%16','n':'0..7; planar YUV420 except high444; planeX/planeY are local plane coordinates'},'pts_us':[n*1000000//rate for n in range(frames)],'commands':commands,'fixtures':fixtures}
(root/'fixtures-manifest.json').write_text(json.dumps(manifest,indent=2),encoding='utf-8')
(root/'FIXTURE-LICENSE.txt').write_text('Synthetic AV1 fixture pixels, generated media and fixture-generation code in this directory are dedicated to the public domain under CC0-1.0 by Novum contributors. No third-party video/image/audio input is used. The downloaded encoder wheel and extracted executable are build tools with their own separate licenses, retained in encoder/.\n',encoding='utf-8')
print(json.dumps({'fixtures':[{k:f[k] for k in ('name','ivf_size','ivf_sha256','bits','transfer','pixel_round_trip_exact','webm_size')} for f in fixtures],'pts_us':manifest['pts_us'],'manifest':str(root/'fixtures-manifest.json')},indent=2))


import shutil
output=Path(cli_options.output_dir).resolve()
output.mkdir(parents=True,exist_ok=True)
selected=['av1-sdr8.ivf','av1-sdr10.ivf','av1-pq10.ivf','av1-hlg10.ivf','av1-professional12.ivf','av1-high444.ivf','av1-ycgco10.ivf','av1-sdr8.webm']
for filename in selected:
    shutil.copyfile(root/filename,output/filename)
small_manifest={key:manifest[key] for key in ['content_origin','content_license','input_formula','pts_us']}
small_manifest['generator']='ffmpeg-decoder/tools/generate_av1_fixtures.py'
small_manifest['tool']={'pypi_metadata_url':metadata_url,'wheel':'imageio_ffmpeg-0.6.0-py3-none-win_amd64.whl','wheel_sha256':'02fa47c83703c37df6bfe4896aab339013f62bf02c5ebf2dce6da56af04ffc0a','ffmpeg_sha256':hashlib.sha256(encoder.read_bytes()).hexdigest(),'ffmpeg_version':(root/'version.txt').read_text(encoding='utf-8').splitlines()[0],'libaom_version':'3.10.0-110-g3817481261','reference_decoder':'libaom-av1; this encoder wheel has no libdav1d'}
small_manifest['fixtures']=[]
for f in fixtures:
    item={key:value for key,value in f.items() if key not in ('ivf','webm','webm_size','webm_sha256')}
    item['ivf']=Path(f['ivf']).name
    if f['name']=='av1-sdr8':
        item.update({'webm':'av1-sdr8.webm','webm_size':f['webm_size'],'webm_sha256':f['webm_sha256']})
    small_manifest['fixtures'].append(item)
(output/'manifest.json').write_text(json.dumps(small_manifest,indent=2)+'\n',encoding='utf-8')
shutil.copyfile(root/'FIXTURE-LICENSE.txt',output/'LICENSE.txt')
print('Verified and copied fixture media bytes:',sum((output/f).stat().st_size for f in selected))
