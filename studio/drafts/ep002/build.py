"""Монтаж: кліпи + голос + звуки кліпів + субтитри."""
import sys,os,re,subprocess,json,numpy as np,cv2
sys.path.insert(0,'/home/claude/work/studio/studio')
import studio as s, soundfile as sf
from make import S
from PIL import Image
import imageio_ffmpeg
FF=imageio_ffmpeg.get_ffmpeg_exe(); R=48000
PICK={1:'l01',2:'l02_0',3:'l03',4:'l04',5:'l05_0',6:'l06_0',7:'l07',8:'l08_0',9:'l09_0',10:'l10',11:'l11_0',12:'l12',13:'l13_0',14:'l14',15:'l15_0'}
def voice(i):
    a,sr=sf.read(PICK[i]+'.wav',dtype='float32'); a=a[:, 0] if a.ndim>1 else a
    L=np.flatnonzero(np.abs(a)>.012); a=a[max(0,L[0]-400):L[-1]+1500]
    a=np.interp(np.arange(0,len(a),sr/R),np.arange(len(a)),a).astype(np.float32); return a/np.sqrt((a**2).mean())*.09
LEAD={1:.35,2:.2,6:.35,8:.15,13:.15,15:.5}; TAIL={1:.25,3:.45,4:.25,5:.3,6:.6,7:.35,8:.5,9:.45,10:.3,12:.5,13:.45,14:.5,15:1.0}
def plan():
    P=[];t=0
    for i in range(1,16):
        v=voice(i); d=max(2.6,LEAD.get(i,.1)+len(v)/R+TAIL.get(i,.25)); P.append((i,t,d,v)); t+=d
    return P,t
if __name__=='__main__':
    P,total=plan(); out=sys.argv[2]; folder=sys.argv[1]
    n=int(total*R); V=np.zeros(n+R,np.float32); B=np.zeros(n+R,np.float32); subs=[]; rng=np.random.default_rng(3); tt=np.arange(n+R)/R
    for f,g in ((41,.05),(55,.045),(82.4,.022),(110.6,.012)): B+=(g*np.sin(2*np.pi*f*tt)*(.65+.35*np.sin(2*np.pi*tt/(6+f/30)))*(0.6+0.7*tt/total)).astype(np.float32)
    clips=[]
    for i,t,d,v in P:
        a=int((t+LEAD.get(i,.1))*R); V[a:a+len(v)]+=v
        subs+=s.captions({"scenes":[{"text":S[i-1][0].replace('...',',')}]},[v],[t+LEAD.get(i,.1)])
        fx=s.effect(S[i-1][2],d,rng)*.5; b=int(t*R); B[b:b+len(fx)]+=fx
        import glob
        c=sorted(glob.glob(f'{folder}/e2v{i:02d}*.mp4'))[-1]; clips.append(c)
        r=subprocess.run([FF,'-loglevel','error','-i',c,'-ac','1','-ar',str(R),'-f','f32le','-'],capture_output=True).stdout
        amb=np.frombuffer(r,np.float32)[:int(d*R)].copy()
        if len(amb): 
            k=min(2400,len(amb)//4); amb[:k]*=np.linspace(0,1,k); amb[-k:]*=np.linspace(1,0,k); rms=np.sqrt((amb**2).mean())+1e-5; amb*=min(1.5,.03/rms); B[b:b+len(amb)]+=amb
    env=np.convolve(np.abs(V),np.ones(4800)/4800,'same'); B*=1-.45*np.minimum(1,env/.04)
    (V+B)[:n].astype('<f4').tofile('a.f32')
    cmd=[FF,'-y','-loglevel','error','-f','rawvideo','-pix_fmt','bgr24','-s','1080x1920','-r','24','-i','-','-f','f32le','-ar',str(R),'-ac','1','-i','a.f32','-af',s.level('a.f32'),'-ar',str(R),'-c:a','aac','-b:a','192k','-c:v','libx264','-preset','medium','-crf','18','-pix_fmt','yuv420p','-movflags','+faststart','-shortest',out]
    p=subprocess.Popen(cmd,stdin=subprocess.PIPE); k=-1; cap=None; last=None
    for f in range(int(total*24)):
        t=f/24; i=max(j for j,x in enumerate(P) if t>=x[1]-1e-6)
        if i!=k: cap=cv2.VideoCapture(clips[i]); k=i
        if P[i][0]==5 and round((t-P[i][1])*24)%2 and last is not None: im=last
        else:
            ok,im=cap.read(); im=im if ok else last; last=im
        h,w=im.shape[:2]; z=max(1080/w,1920/h); big=cv2.resize(im,(round(w*z),round(h*z)),interpolation=cv2.INTER_CUBIC); y=(big.shape[0]-1920)//2; x=(big.shape[1]-1080)//2; im=big[y:y+1920,x:x+1080].copy()
        for a,b,text in subs:
            if a<=t<b:
                c=s.caption_image(text); q=min(1,.86+(t-a)*1.6); c=cv2.resize(c,None,fx=q,fy=q,interpolation=cv2.INTER_AREA) if q<1 else c
                h,w=c.shape[:2]; X,Y=(1080-w)//2,int(1920*.71)-h//2; al=c[:,:,3:]/255; im[Y:Y+h,X:X+w]=im[Y:Y+h,X:X+w]*(1-al)+c[:,:,2::-1]*al
        p.stdin.write(im.tobytes())
    p.stdin.close(); print(p.wait(),total)
