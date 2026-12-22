(function(){var t=document.querySelector('select[name="type"]'),s=document.querySelector('select[name="startMode"]'),e=document.querySelector('select[name="endMode"]');
if(!t||!s||!e)return;
t.addEventListener('change',function(){if(t.value!=='ABSENT')return;s.value='REMOVE';e.value='REMOVE';
['start','end'].forEach(function(n){var i=document.querySelector('input[name="'+n+'"]');if(i)i.value='';});});})();
