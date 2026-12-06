<script lang="ts">
  import { useDesktopApi } from '../../shared/state/desktop-context';
  import { useNativeSnapshot } from '../../shared/state/native-snapshot.svelte';
  import { dictionaryOptionSnapshot } from '../dictionary/model';

  const api = useDesktopApi();
  const regex = useNativeSnapshot('dictionary.regex.snapshot', dictionaryOptionSnapshot, 'dictionary.regex.changed');
  const example = String.raw`#@regex (?i)\bкод[ \t]+([0-9]+)\b → Код № $1`;
  let busy = $state(false);
  let error = $state(false);

  async function toggle(event: Event) {
    const control = event.currentTarget as HTMLInputElement;
    if (!regex.value || busy) return;
    busy = true;
    error = false;
    try {
      regex.accept(await api.invoke('dictionary.setRegex', { enabled: control.checked, revision: regex.value.revision }));
    } catch {
      error = true;
      void regex.refresh();
    } finally {
      control.checked = regex.value?.enabled === true;
      busy = false;
    }
  }
</script>

<section>
  <label class="setting-row">
    <strong>Регулярные выражения в словаре</strong>
    <input type="checkbox" role="switch" checked={regex.value?.enabled === true}
      disabled={!regex.value || busy || regex.failed} onchange={toggle} />
  </label>
  {#if regex.failed}
    <p role="alert">Не удалось загрузить настройку. <button onclick={regex.refresh}>Повторить</button></p>
  {/if}
  {#if error}<p role="alert">Не удалось изменить настройку.</p>{/if}
  {#if regex.value?.enabled}
    <p>Включите «Использовать словарь замен». В большом поле словаря добавьте строку в формате <code>#@regex шаблон → замена</code>.</p>
    <pre><code>{example}</code></pre>
    <p>«код 42» → «Код № 42». <code>$1</code> подставляет цифры, найденные в первой группе.</p>
    <p>Правила синхронизируются со словарём. Переключатель действует на этом устройстве.</p>
  {/if}
</section>

<style>
  pre { white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
