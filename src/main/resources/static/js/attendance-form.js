(function(){var t=document.querySelector('select[name="type"]'),sm=document.querySelector('select[name="startMode"]'),em=document.querySelector('select[name="endMode"]'),
si=document.querySelector('input[name="start"]'),ei=document.querySelector('input[name="end"]');
if(!t||!sm||!em||!si||!ei)return;
var fresh=si.type==='time'&&ei.type==='time';
if(fresh){sm.parentNode.style.display='none';em.parentNode.style.display='none';}
function sync(){if(!fresh)return;sm.value=si.value?'MINUTE':'REMOVE';em.value=ei.value?'MINUTE':'REMOVE';}
t.addEventListener('change',function(){if(t.value!=='ABSENT')return;sm.value='REMOVE';em.value='REMOVE';si.value='';ei.value='';});
si.addEventListener('input',sync);ei.addEventListener('input',sync);si.addEventListener('change',sync);ei.addEventListener('change',sync);sync();})();
