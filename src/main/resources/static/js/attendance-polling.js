(() => {
    'use strict';
    const root = document.getElementById('poll-root');
    if (!root) return;
    const el = id => document.getElementById(id);
    const kind = root.dataset.kind, date = root.dataset.date;
    const endpoint = root.dataset.endpoint, sessionUrl = root.dataset.session;
    let pageUrl = root.dataset.pageUrl, enabled = root.dataset.enabled === 'true';
    let initialCards = null;
    let generation = 0, pending = false, stopped = false, dirty = false, hidden = document.hidden;
    let lastAuth = Date.now(), timer = null, authFailed = false, checkSession = false, recheckVisible = false;
    const period = 5000, offlineLimit = 15000;
    const day = () => new Intl.DateTimeFormat('en-CA', {timeZone:'Asia/Tokyo', year:'numeric', month:'2-digit', day:'2-digit'}).formatToParts(new Date()).reduce((a,p) => (a[p.type]=p.value,a),{});
    const today = () => {const p=day();return `${p.year}-${p.month}-${p.day}`;};
    const say = msg => {const p=el('poll-message');if(p)p.textContent=msg;};
    const invalidate = () => {generation++;};
    function close(message) {
        stopped=true;invalidate();clearInterval(timer);pageUrl=null;
        const content=el('private-content');if(content)content.replaceChildren();
        for(const key of ['pageUrl','date'])delete root.dataset[key];
        el('login-again').hidden=false;el('outside-message').textContent=message;
        // Remove potentially identifying search terms from the current history entry.
        try { history.replaceState(null,'',location.pathname); } catch (_) { /* content already cleared */ }
    }
    function markStale(){authFailed=true;checkSession=true;say('更新失敗：表示は古い情報です。最終正常取得日時を確認してください。');}
    function warning(value){el('session-warning').hidden=!value;}
    function isCurrent(g){return !stopped&&!hidden&&!document.hidden&&generation===g;}
    function safeHref(value){
        if(typeof value!=='string')throw Error('invalid link');
        const u=new URL(value,location.href);
        const base=new URL(endpoint,location.href).pathname.replace(/\/(?:dashboard|attendance)\/data$/,'');
        if(u.origin!==location.origin||!new RegExp('^'+base.replace(/[.*+?^${}()|[\]\\]/g,'\\$&')+'/attendance(?:/[0-9]+|/new)?$').test(u.pathname))throw Error('invalid link');
        return u.href;
    }
    function decimal(value){if(typeof value!=='string'||!/^(0|[1-9][0-9]*)$/.test(value))throw Error('invalid count');return BigInt(value);}
    function render(data){
        if(data.date!==date||typeof data.asOf!=='string'||typeof data.warning!=='boolean')throw Error('invalid response');
        if(kind==='dashboard'){
            const nodes=el('count-cards').querySelectorAll('.count-value');
            if(!Array.isArray(data.cards)||nodes.length!==data.cards.length)throw Error('invalid cards');
            data.cards.forEach(c=>decimal(c.value));if(initialCards===null)initialCards=Array.from(nodes,n=>n.textContent);nodes.forEach((n,i)=>{n.textContent=data.cards[i].value;});const stale=el('roster-stale');if(stale)stale.hidden=data.cards.every((c,i)=>c.value===initialCards[i]);
        }else{
            const total=decimal(data.total), page=decimal(data.page), max=decimal(data.maxPage);
            if(page<1n||max<page||!Array.isArray(data.rows)||data.rows.length>20||max!==(total===0n?1n:(total-1n)/20n+1n)||BigInt(data.rows.length)!==(total-(page-1n)*20n>20n?20n:total-(page-1n)*20n))throw Error('invalid page');
            const frag=document.createDocumentFragment();
            for(const r of data.rows){
                const tr=document.createElement('tr');
                const cell=(text,cls)=>{const td=document.createElement('td');if(cls)td.className=cls;td.textContent=String(text);tr.append(td);return td;};
                const badgeClass={'通所中':'s-in','在宅利用中':'s-in','退所済み':'s-done','在宅利用終了':'s-done','未確認':'s-wait','終了未登録':'s-bad','履歴確認':'s-bad','欠席':'s-abs'}[r.state]||'';
                cell(`${r.name}（ID ${r.userId}）`);cell(r.date,'nw');
                const st=document.createElement('td');const bd=document.createElement('span');bd.className='badge'+(badgeClass?' '+badgeClass:'');bd.textContent=String(r.state);st.append(bd);
                const small=text=>{const e=document.createElement('small');e.textContent=String(text);st.append(e);};small(r.type);if(r.review)small(r.review);tr.append(st);
                cell(r.plan);cell(r.actual,'nw');
                const planless=String(r.late).startsWith('判定不能（予定なし')&&String(r.early).startsWith('判定不能（予定なし');
                cell(planless?'予定なし（判定なし）':`遅刻：${r.late}\n早退：${r.early}`,'pre');cell(r.usage,'nw');
                const td=document.createElement('td');td.className='nw';if(r.href!==null){const a=document.createElement('a');a.href=safeHref(r.href);a.textContent=r.action;td.append(a);}tr.append(td);frag.append(tr);
            }
            const u=new URL(pageUrl,location.href);u.searchParams.set('page',data.page);
            const links=[['prev',page>1n,page-1n],['next',page<max,page+1n]].map(([id,show,n])=>{const href=new URL(u);href.searchParams.set('page',String(n));return [id,show,href.href];});
            const scrollX=window.scrollX, scrollY=window.scrollY, scroller=el('attendance-rows').closest('.scroll'), left=scroller.scrollLeft;
            el('attendance-rows').replaceChildren(frag);el('empty-message').hidden=data.rows.length!==0;
            el('total').textContent=data.total;el('page').textContent=data.page;el('max-page').textContent=data.maxPage;
            links.forEach(([id,show,href])=>{const a=el(id);a.hidden=!show;if(show)a.href=href;else a.removeAttribute('href');});
            pageUrl=u.href;root.dataset.pageUrl=pageUrl;scroller.scrollLeft=left;window.scrollTo(scrollX,scrollY);
        }
        el('as-of').textContent=data.asOf;warning(data.warning);say('');
    }
    async function tick(){
        if(stopped||hidden||document.hidden||pending)return;
        if(authFailed&&Date.now()-lastAuth>=offlineLimit){close('認証状態を確認できないため、情報を消去しました。');return;}
        if(enabled&&today()!==date){enabled=false;invalidate();say('日付が変わりました。対象日は変更せず自動更新を停止しました。');}
        const updating=enabled&&!dirty&&!checkSession&&!recheckVisible;
        const g=generation;pending=true;
        // Historical/dirty views never refresh attendance; only non-extending session checks.
        const u=new URL(updating?endpoint:sessionUrl,location.href);
        if(updating){if(kind==='dashboard')u.searchParams.set('date',date);else u.search=new URL(pageUrl,location.href).search;}
        const ctl=new AbortController();const timeout=setTimeout(()=>ctl.abort(),4000);
        try {
            const response=await fetch(u.href,{method:'GET',credentials:'same-origin',cache:'no-store',redirect:'error',signal:ctl.signal});
            if(!isCurrent(g))return;
            if(response.status===401||response.status===403){close('認証が失効したため、情報を消去しました。');return;}
            if(updating&&response.status===409){enabled=false;invalidate();say('日付が変わりました。自動更新を停止しました。');return;}
            if(!response.ok)throw Error('read failed');
            const data=await response.json();if(!isCurrent(g))return;
            if(!updating){if(data.mustChangePassword!==false||typeof data.warning!=='boolean'){close('認証状態が変更されました。');return;}warning(data.warning);checkSession=false;}
            else {if(today()!==date){enabled=false;invalidate();say('日付が変わりました。自動更新を停止しました。');return;}render(data);}
            lastAuth=Date.now();authFailed=false;
            if(recheckVisible){recheckVisible=false;el('private-content').hidden=false;if(enabled&&!dirty)say('再表示：次の取得まで前回の情報を表示しています。');}
        }catch(_){if(isCurrent(g))markStale();}finally{clearTimeout(timeout);pending=false;}
    }
    const form=el('search-form');
    if(form){const edit=()=>{dirty=true;invalidate();say('検索条件編集中：勤怠の自動更新を停止しています。');};form.addEventListener('input',edit);form.addEventListener('change',edit);form.addEventListener('submit',()=>{dirty=true;invalidate();});}
    const logout=el('logout-form');if(logout)logout.addEventListener('submit',()=>{stopped=true;invalidate();clearInterval(timer);el('private-content').hidden=true;});
    document.addEventListener('visibilitychange',()=>{hidden=document.hidden;invalidate();if(stopped)return;if(hidden){el('private-content').hidden=true;recheckVisible=true;}else{if(authFailed&&Date.now()-lastAuth>=offlineLimit)close('認証状態を確認できないため、情報を消去しました。');else void tick();}});
    // Do not restore sensitive DOM or stale in-flight responses from the back/forward cache.
    window.addEventListener('pagehide',()=>close('画面を離れたため情報を消去しました。再度ログインしてください。'));
    window.addEventListener('pageshow',e=>{if(e.persisted&&!stopped)close('再認証してください。');});
    if(hidden){el('private-content').hidden=true;recheckVisible=true;}
    timer=setInterval(()=>{void tick();},period);
})();
