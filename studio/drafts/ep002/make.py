import json
H="a thin young man about 25 with messy brown hair, round glasses, wearing a plain grey t-shirt and dark blue pajama pants, barefoot."
STYLE="Modern 2D animated horror film still, bold clean ink outlines, cel shading, dramatic cinematic lighting with cold blue shadows and warm amber light, detailed atmospheric background, very expressive face, dynamic camera angle, vertical composition, no text, no letters, no watermark."
S=[
("My landlord had one rule. Never answer the intercom at three fifteen.","Low angle close-up of an old wall intercom with a tiny dark screen and one red glowing light in a dark apartment hallway, the man stands far behind it in the shadows, staring at it nervously.","buzz",.55),
("Third night... it would not stop buzzing. So I answered.","Side close-up of the man pressing the wall intercom button with one finger, leaning in, sweating, wide scared eyes, red light on his face, dark hallway behind him.","buzz",.6),
("Don't let me in, it whispered. In MY voice.","Extreme close-up of the man's shocked face, eyes huge behind round glasses, mouth open, red intercom light reflecting in the lenses.","none",.75),
("I switched on the screen. It was me. Barefoot. Soaking wet. Shaking his head.","Grainy blue security camera view from high above: the man stands alone outside a building door at night in heavy rain, soaking wet, looking up with terrified eyes.","rain",.65),
("Then he pointed up. At my window.","Night street in heavy rain, low angle from behind the soaking wet man, his arm raised, pointing up at one single lit yellow window on the fourth floor of a tall dark apartment building.","rain",.6),
("And behind me... the kitchen light clicked on.","The man stands frozen in the dark hallway facing us, terrified, far behind him an open doorway blazes with bright amber kitchen light.","click",.6),
("Someone was at my sink, drinking water. Wearing my shirt.","View from a dark hallway through a doorway into an amber lit kitchen: a man with messy brown hair in a grey t-shirt seen from behind, standing at the sink, holding a glass of water.","none",.6),
("He turned around. My face. But he was smiling... and I wasn't.","Close-up in a dim amber kitchen: the man with an unnaturally wide creepy smile showing teeth, head tilted, light glaring white on his round glasses so the eyes are hidden.","heartbeat",.75),
("You answered, he said. Now we switch.","The smiling man steps out of the amber kitchen doorway toward us, reaching one long hand to the camera, his face half in black shadow, glasses glowing white, creepy wide smile.","heartbeat",.7),
("I ran! Four floors down, no shoes, straight out into the rain!","Dynamic high angle: the terrified man sprints down a steep dark concrete stairwell, one hand on the railing, mouth open, looking back over his shoulder, long shadows.","heartbeat",.9),
("The door slammed shut behind me. Locked.","Outside at night in heavy rain: the soaking wet barefoot man pulls at the handle of a closed heavy metal building door with both hands, panicking.","knock",.75),
("I hit the button for my own apartment. Again. And again.","Close-up in heavy rain: the soaking wet man presses a button on an outdoor intercom panel beside the door, water running down his face and glasses, desperate eyes.","buzz",.75),
("The clock on the corner said three fifteen.","Rainy empty night street, a round old street clock with plain hands on a pole glowing in the fog, the soaking wet man small in the foreground looking up at it.","tick",.55),
("Then somebody picked up. And I knew exactly what to say.","Close-up of the soaking wet man leaning to the outdoor intercom speaker, suddenly still, horrified realization in his eyes, red light on his wet face, rain.","none",.55),
("Don't... let me in.","Extreme close-up of the soaking wet man's face looking straight up into the camera, tears and rain on his cheeks, slowly shaking his head, terrified, blue light.","none",.7),
]
if __name__=='__main__':
    import os
    os.makedirs('ep002',exist_ok=True)
    json.dump({"hero":H,"narrator":"","idea":"loop","last_line":"","place":""},open('ep002/idea.json','w'))
    json.dump({"title":"Never answer the intercom at 3:15","description":"","hashtags":[],"voice":"am_michael","hero":H,"style":STYLE,"scenes":[{"text":t,"picture":p,"sound":s,"seed":3000+i} for i,(t,p,s,e) in enumerate(S)]},open('ep002/script.json','w'),ensure_ascii=False,indent=1)
    print(sum(len(t.split()) for t,*_ in S))
