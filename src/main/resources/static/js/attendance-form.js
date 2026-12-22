(function(){var t=document.querySelector('select[name="type"]'),sm=document.querySelector('select[name="startMode"]'),em=document.querySelector('select[name="endMode"]'),
si=document.querySelector('input[name="start"]'),ei=document.querySelector('input[name="end"]');
if(!t||!sm||!em||!si||!ei||si.type!=='time'||ei.type!=='time')return;
var init={s:si.value,e:ei.value,sm:sm.value,em:em.value};
sm.parentNode.style.display='none';em.parentNode.style.display='none';
function mode(v,iv,im){if(v==='')return (v===iv&&im==='KEEP')?'KEEP':'REMOVE';if(v===iv)return (im==='KEEP'||im==='SECOND')?im:'MINUTE';return 'MINUTE';}
function sync(){sm.value=mode(si.value,init.s,init.sm);em.value=mode(ei.value,init.e,init.em);}
t.addEventListener('change',function(){if(t.value==='ABSENT'){si.value='';ei.value='';sm.value='REMOVE';em.value='REMOVE';}else sync();});
['input','change'].forEach(function(ev){si.addEventListener(ev,sync);ei.addEventListener(ev,sync);});
if(t.value==='ABSENT'&&(si.value||ei.value)){si.value='';ei.value='';sm.value='REMOVE';em.value='REMOVE';}else sync();})();
