<script lang="ts">
  import { debugOptions, type DictationDebugOptions } from './debug';
  import { useDesktopApi } from '../../shared/state/desktop-context';
  import { useNativeSnapshot } from '../../shared/state/native-snapshot.svelte';
  const api = useDesktopApi();
  const debug = useNativeSnapshot('dictationDebug.snapshot', debugOptions, 'dictationDebug.changed');
  const options = [
    { key: 'terms', label: 'Показывать замены терминов' },
    { key: 'improvement', label: 'Показывать улучшение текста' },
    { key: 'timing', label: 'Показывать время обработки' },
  ] as const;
  let busy=$state(false), error=$state('');
  async function toggle(key: keyof DictationDebugOptions, event: Event) {
    const control=event.currentTarget as HTMLInputElement;
    if (!debug.value || busy) return;
    busy=true;error='';
    try { debug.accept(await api.invoke('dictationDebug.configure', {...debug.value,[key]:control.checked})); }
    catch { error='Не удалось изменить режим.'; }
    finally {control.checked=debug.value?.[key] ?? false;busy=false;}
  }
</script>
<section class="surface">
  <h2>Отладка диктовки</h2>
  <p>Выбранные сведения добавляются прямо во вставляемый текст. Режим действует до выхода из Говоруна.</p>
  {#if debug.value}
    {#each options as option (option.key)}
      <label class="setting-row">
        <strong>{option.label}</strong>
        <input
          type="checkbox"
          role="switch"
          checked={debug.value[option.key]}
          disabled={busy}
          onchange={(event) => toggle(option.key, event)}
        />
      </label>
    {/each}
  {:else if debug.failed}<p role="alert">Не удалось загрузить настройки. <button onclick={debug.refresh}>Повторить</button></p>{/if}
  {#if error}<p role="alert">{error}</p>{/if}
</section>
