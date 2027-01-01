import json
M="an adult man of thirty with a long angular face, light stubble, short messy dark brown hair, thin rectangular glasses and a plain grey t-shirt"
ST="Modern 2D adult animated horror series still, realistic adult body proportions, bold clean ink outlines, cel shading, dramatic cinematic light with cold blue shadows and warm amber light, detailed background, no text, no letters, no watermark."
P=[
f"Extreme close-up of an old metal wall intercom with a small dark screen and one glowing red light, filling the left half of the picture. Far behind it, out of focus, at the end of a dark apartment hallway stands {M}, staring at it nervously.",
f"Close-up, head and shoulders, side view: {M} presses the button of a wall intercom with one finger and leans his ear to it, sweating, scared eyes, red light on his face, dark hallway behind.",
f"Extreme close-up of only the face, filling the whole frame: {M}, eyes wide with shock, mouth slightly open, red light reflected in his glasses, black background.",
f"High angle security camera view, grainy blue monochrome picture, looking steeply down: {M} stands alone on a wet doorstep at night in heavy rain, soaked clothes sticking to his body, barefoot, looking up at us with terrified eyes.",
f"Seen from behind, low angle, rainy night street: the back of a soaked man in a grey t-shirt, his right arm raised, pointing up at one single lit yellow window high on a tall dark apartment building.",
f"Medium close-up, chest up: {M} stands in a dark hallway facing us, frozen with fear, half his face in shadow. Behind him an open doorway blazes with bright amber kitchen light.",
f"View from a dark hallway through a half open door into an amber lit kitchen. One single man seen only from behind, dark brown hair, grey t-shirt, stands at the sink holding a glass of water. Nobody else. The black door frame fills the edges of the picture.",
f"Close-up of the face, head tilted: {M}, with an unnaturally wide creepy smile full of teeth, his glasses reflecting pure white light so the eyes are hidden, amber kitchen light from behind, deep shadows.",
f"{M} walks out of an amber lit kitchen doorway straight toward us, one big hand reaching into the camera in the foreground, creepy wide smile, glasses glowing white, face half in black shadow. Wide angle lens.",
f"Dynamic high angle: {M}, in dark blue pajama pants, barefoot, sprints down a steep dark concrete stairwell, one hand on the railing, looking back over his shoulder in panic, long shadows.",
f"Medium shot, rainy night: {M}, soaking wet, pulls with both hands at the handle of a closed heavy metal building door, panicking, rain pouring, one lamp above the door.",
f"Close-up, head and shoulders, rainy night: {M}, soaking wet, water running down his face, presses a button on an outdoor intercom panel on a brick wall, desperate eyes, red light on his cheek.",
f"Low angle looking up at a big round glowing street clock on an iron pole against a black rainy sky, fog, heavy rain, empty dark street, nobody in the picture. The clock has simple hands: the short hour hand points to three, the long minute hand also points to three.",
f"Extreme close-up, side view: {M}, soaking wet, his ear and cheek pressed to an outdoor metal intercom speaker, eyes wide with sudden horrified understanding, rain drops, red light.",
f"High angle extreme close-up of the face: {M}, soaking wet hair stuck to his forehead, looking straight up into the camera, rain and tears on his cheeks, pleading terrified eyes, cold blue light, black background.",
]
assert len(P)==15
import os
os.makedirs('/mnt/user-data/outputs/q2',exist_ok=True)
for i,p in enumerate(P):
    json.dump({"cli":{"prompt":ST+" "+p,"seed":4100+i,"out":f"e2q{i+1:02d}.png","w":768,"h":1344}},open(f'/mnt/user-data/outputs/q2/01-q{i+1:02d}.json','w'))
