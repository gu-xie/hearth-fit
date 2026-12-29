'use strict'
const by = id => document.getElementById(id)
const buttons = Array.from(document.querySelectorAll('#routine button'))
const search = by('findLift')
const catalog = by('routine')
let family = 'All'
let order = buttons.map((_,i)=>i)
let rail = []
const symmetric = {frames:[60,60], fps:30}
let clock = symmetric, duration = 4
const stage = by('screen')
const mark = by('pathCanvas').getContext('2d')
const motionPreference = matchMedia('(prefers-reduced-motion:reduce)')
const colors = {Push:'#69CEFF',Pull:'#BCA6FF',Legs:'#FFB47E',Core:'#72DDB6'}
const darkInk = {Push:'#0964BB',Pull:'#6851B7',Legs:'#9E511C',Core:'#0A7156'}
const darkMedia = matchMedia('(prefers-color-scheme: dark)')
let selected = 0, camera = 0, showPath = true, loop = Boolean(search), speed = 1
let running = !motionPreference.matches, dragging = false, current = null, drawnPhase = -1
let noticeTimeout, frameID = 0, visibilityResume = false, switchSerial=0
const paths = () => lifts[selected].tracks[camera]
const pad = n => String(n).padStart(2,'0')
function applyTheme(){
    // Determine the surrounding theme from the host's computed text color.
    const raw = getComputedStyle(by('guide')).color.match(/[\d.]+/g)?.map(Number)
    const dark = raw && raw.length>=3 && raw.some(n=>n>1) ? .21*raw[0]+.72*raw[1]+.07*raw[2]>148 : darkMedia.matches
    for(const [i,button] of buttons.entries()){
        button.style.setProperty('--row-ink',(dark?colors:darkInk)[lifts[i].group])
    }
    by('guide').style.setProperty('--accentInk',(dark?colors:darkInk).Push)
}
function say(message){
    clearTimeout(noticeTimeout)
    by('notice').textContent=message
    by('notice').classList.add('show')
    noticeTimeout=setTimeout(()=>by('notice').classList.remove('show'),1230)
}
function dot(x,y,r,c){
    mark.beginPath();mark.arc(x*960,y*800,r,0,Math.PI*2);mark.fillStyle=c;mark.fill()
}
function curve(track,last,color,thick,dash){
    mark.setLineDash(dash);mark.lineWidth=thick;mark.strokeStyle=color;mark.lineJoin='round';mark.lineCap='round'
    mark.beginPath()
    for(let i=0;i<=last;i++){
        const point=track[i]
        const x=point[0]*960,y=point[1]*800
        if(i===0)mark.moveTo(x,y);else mark.lineTo(x,y)
    }
    mark.stroke()
}
function paint(t){
    const time = Math.max(0,Math.min(duration,t)), item = lifts[selected]
    const frame = Math.min(Math.round(duration*clock.fps)-1,Math.floor(time*clock.fps+.0001))
    const segment = rail.findIndex(step=>frame < step.end)
    const {start,end} = rail[segment], phase = segment%2
    const label = item.phase[phase] + (rail.length===4 ? ' · '+(segment<2?'1/2':'2/2') : '')
    if(segment!==drawnPhase){
        by('phase').textContent=label
        by('cue').textContent=item.cues[phase]
        drawnPhase=segment
    }
    by('scrub').value=String(Math.round(1000*time))
    by('scrub').setAttribute('aria-valuetext',label+', '+time.toFixed(1)+' seconds')
    for(const bar of rail){
        const fraction = (time*clock.fps-bar.start)/(bar.end-bar.start)
        bar.fill.style.transform='scaleX('+Math.min(1,Math.max(0,fraction))+')'
    }
    mark.clearRect(0,0,960,800)
    if(!showPath || !current?.classList.contains('show'))return
    const local = item.timing ? frame-start : Math.max(0,Math.min(54,phase===0?frame-5:119-frame))
    const tint=darkInk[item.group]
    for(const path of paths()){
        const track=item.timing ? path.slice(start,end) : path
        const last=track.length-1
        if(item.timing && phase===1)track.reverse()
        const k=item.timing && phase===1 ? last-local : local
        curve(track,last,'rgba(255,255,255,0.78)',7.2,[])
        curve(track,last,'rgba(0,0,0,0.42)',3.8,[7,11])
        curve(track,k,'rgba(255,255,255,0.82)',9.2,[])
        curve(track,k,tint,5.4,[])
        for(const p of [track[0],track[last]]){
            dot(p[0],p[1],8,'rgba(255,255,255,0.92)');dot(p[0],p[1],5,tint)
        }
        const [x,y] = track[k]
        dot(x,y,16,'rgba(0,0,0,0.22)');dot(x,y,13.5,'rgba(255,255,255,0.95)');dot(x,y,10,tint);dot(x,y,4.4,'#FFFFFF')
    }
}
const labels = (id,title) => {
    by(id).setAttribute('aria-label',title)
    by(id).title=title
}
function updateControls(){
    const action=running?'Pause':'Play'
    labels('playback',action)
    labels('touch',action+' demonstration')
    by('playback').querySelector('use').setAttribute('href',running?'#i-pause':'#i-play')
    by('guide').classList.toggle('running',running)
    by('tempo').classList.toggle('alt',speed===.5)
    by('tempo').textContent=speed===1?'1×':'0.5×'
    by('camera').setAttribute('aria-pressed',String(camera===1))
    labels('camera','Switch to '+lifts[selected].angles[1-camera].toLowerCase()+' view')
    by('repeat').setAttribute('aria-pressed',String(loop))
    by('tempo').setAttribute('aria-pressed',String(speed===.5))
    by('trace').setAttribute('aria-pressed',String(showPath))
}
function tick(){
    if(!current)return
    if(!dragging)paint(current.currentTime)
    if(running && !dragging)frameID=requestAnimationFrame(tick)
}
function play(){
    if(!current)return
    const source=current
    source.playbackRate=speed
    if(running&&!dragging){
        source.play().catch(error=>{
            if(current!==source||!running||dragging||error.name==='AbortError')return
            running=false;updateControls()
            if(error.name!=='NotAllowedError')say('Open the downloaded preview to play')
        })
    }else source.pause()
    cancelAnimationFrame(frameID);tick()
    updateControls()
}
function toggle(flash=false){
    running=!running
    if(flash){
        const element=by('flash')
        element.querySelector('use').setAttribute('href',running?'#i-play':'#i-pause')
        element.classList.remove('flash')
        void element.offsetWidth;element.classList.add('flash')
    }
    play()
}
const clips = new Map()
function prepare(i,v){
    const key = String(i)+'-'+String(v)
    if(!clips.has(key)){
        const video=document.createElement('video')
        video.setAttribute('aria-hidden','true');video.playsInline=true;video.muted=true
        video.setAttribute('playsinline','');video.setAttribute('muted','')
        video.preload='auto';video.disablePictureInPicture=true;video.controls=false
        video.src=media[i][v]
        clips.set(key,video)
        // Retain only the current pair and adjacent lifts on memory-constrained devices.
        while(clips.size>6){
            const [oldKey,old]=clips.entries().next().value
            clips.delete(oldKey)
            if(old===current){
                clips.set(oldKey,old)
                continue
            }
            old.pause()
            old.removeAttribute('src')
            old.load()
        }
        video.onloadeddata=()=>{ if(video===current && !video.seeking) reveal(video) }
        video.onseeked=()=>{ if(video===current){reveal(video);paint(video.currentTime)} }
        video.onplaying=()=>{if(video===current)reveal(video)}
        video.onended=()=>{
            if(current!==video||!running||dragging)return
            if(loop){current.currentTime=0;play()}
            else shift(1)
        }
        video.onerror=()=>{if(video===current){running=false;updateControls();say('Open the downloaded preview to play')}}
    }
    return clips.get(key)
}
function reveal(video){
    if(!video.classList.contains('show')){
        video.classList.add('show')
        by('still').hidden=true
        paint(video.currentTime)
    }
}
function move(index,at=0){
    if(current){current.pause();current.classList.remove('show');current.remove()}
    selected=(index+lifts.length)%lifts.length
    drawnPhase=-1
    const serial=++switchSerial
    const item=lifts[selected]
    clock = item.timing || symmetric
    for(const span of document.querySelectorAll('.strip span'))span.remove()
    let frame=0
    rail=clock.frames.map(count=>{
        const span=document.createElement('span'), fill=document.createElement('i')
        span.style.flexGrow=String(count)
        span.appendChild(fill)
        by('scrub').before(span)
        const start=frame
        frame+=count
        return {start,end:frame,fill}
    })
    duration=frame/clock.fps
    by('scrub').max=String(Math.round(duration*1000))
    if(search) {
        const row=buttons[selected].parentElement
        const relative=row.getBoundingClientRect().top-catalog.getBoundingClientRect().top
        if(relative<0 || relative+row.clientHeight>catalog.clientHeight){
            catalog.scrollTop+=relative-(catalog.clientHeight-row.clientHeight)*.5
        }
    }
    by('guide').style.setProperty('--tint',colors[item.group])
    by('muscle').textContent=item.muscle
    by('counter').textContent=pad(selected+1)
    by('sets').textContent=search?item.equipment:item.id==='benchPress'?'3 sets · 5, 4, 3 reps':'3 sets · 10 reps'
    by('lift').textContent=item.name
    by('still').src=buttons[selected].querySelector('img').src
    by('still').hidden=false
    for(const [i,b] of buttons.entries())b.setAttribute('aria-current',String(i===selected))
    current=prepare(selected,camera)
    stage.appendChild(current)
    if(Math.abs(current.currentTime-at)>.001)current.currentTime=at
    if(current.readyState>=2&&!current.seeking)reveal(current)
    paint(at); play()
    if(!motionPreference.matches&&serial>1&&at===0){
        by('lift').animate([{opacity:.46,transform:'translateY(4px)'},{opacity:1,transform:'translateY(0)'}],{duration:195,easing:'ease-out'})
    }
    if(order.length>1)prepare(order[(order.indexOf(selected)+1)%order.length],camera)
    prepare(selected,1-camera)
}
function shift(delta){
    if(!order.length)return
    move(order[(order.indexOf(selected)+delta+order.length)%order.length])
}
if(search){
    const normalize = text => text.toLowerCase().replace(/[^\p{L}\p{N}]/gu, '')
    function applyFilter(){
        const query=normalize(search.value)
        order=[]
        buttons.forEach((button,i)=>{
            const item=lifts[i]
            const matches=(family==='All'||family===item.group) &&
                ([item.name,item.muscle,item.equipment].some(field=>normalize(field).includes(query)) ||
                item.gear.split('|').some(field=>normalize(field).endsWith(query)))
            button.parentElement.hidden=!matches
            if(matches)order.push(i)
        })
        by('noMatches').hidden=order.length>0
        by('matches').textContent=order.length
        by('back').disabled=by('next').disabled=order.length<=1
        catalog.scrollTop=0
        if(order.length && !order.includes(selected))move(order[0])
        if(!order.length && running){running=false;play()}
    }
    search.addEventListener('input',applyFilter)
    for(const control of document.querySelectorAll('.families button')){
        control.onclick=()=>{
            family=control.dataset.group
            for(const b of document.querySelectorAll('.families button'))b.setAttribute('aria-pressed',String(b===control))
            applyFilter()
        }
    }
}
by('tempo').onclick=()=>{speed=speed===1?.5:1;current.playbackRate=speed;updateControls();say(speed===1?'Normal speed':'Half speed')}
by('repeat').onclick=()=>{loop=!loop;updateControls();say(loop?'Repeat this lift':'Play all lifts')}
by('camera').onclick=()=>{camera=1-camera;move(selected,Math.min(current.currentTime,duration-1/clock.fps));say(lifts[selected].angles[camera]+' view')}
by('trace').onclick=()=>{showPath=!showPath;updateControls();paint(current.currentTime);say(showPath?'Path on':'Path off')}
by('touch').onclick=()=>toggle(true)
by('playback').onclick=()=>toggle(false)
by('back').onclick=()=>shift(-1)
by('next').onclick=()=>shift(1)
buttons.forEach((b,i)=>b.onclick=()=>move(i))
const scrub=by('scrub')
scrub.addEventListener('pointerdown',e=>{dragging=true;scrub.setPointerCapture(e.pointerId);play()})
function scrubTo(t){
    const time=Math.min(duration-1/clock.fps,Math.max(0,t))
    current.currentTime=time;paint(time)
}
scrub.addEventListener('input',()=>scrubTo(Number(scrub.value)/1000))
scrub.addEventListener('lostpointercapture',()=>{if(dragging){dragging=false;play()}})
scrub.addEventListener('keydown',e=>{
    if(['ArrowLeft','ArrowRight','ArrowDown','ArrowUp'].includes(e.key)){
        e.preventDefault();scrubTo(current.currentTime+(['ArrowLeft','ArrowDown'].includes(e.key)?-.1:.1))
    }
})
document.addEventListener('keydown',e=>{
    if(e.target.closest('button,input') || e.metaKey || e.ctrlKey || e.altKey)return
    if(e.code==='Space'){e.preventDefault();toggle()}
    if(e.key==='ArrowLeft')shift(-1)
    if(e.key==='ArrowRight')shift(1)
})
document.addEventListener('visibilitychange',()=>{
    if(document.hidden){
        visibilityResume=running
        if(running){running=false;play()}
    }else if(visibilityResume){running=true;visibilityResume=false;play()}
})
motionPreference.addEventListener('change',()=>{if(motionPreference.matches){running=false;play()}})
darkMedia.addEventListener('change',applyTheme)
applyTheme();move(0)
