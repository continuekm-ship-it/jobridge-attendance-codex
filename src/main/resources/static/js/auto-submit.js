(function(){document.querySelectorAll('form[data-auto-form]').forEach(function(f){var timer=null;
f.querySelectorAll('input[data-auto]').forEach(function(i){var first=i.value;
i.addEventListener('change',function(){clearTimeout(timer);timer=setTimeout(function(){var y=parseInt((i.value||'').slice(0,4),10);if(!i.value||isNaN(y)||y<2000||i.value===first)return;if(f.requestSubmit)f.requestSubmit();else f.submit();},600);});});});})();
