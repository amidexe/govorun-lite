<script lang="ts">
  import { useDesktopApi } from '../../shared/state/desktop-context';
  import { editorSnapshot, dictionaryOptionSnapshot, type EditorSnapshot } from './model';
  import { addEntry } from './document';
  import { useNativeSnapshot } from '../../shared/state/native-snapshot.svelte';
  import { dictionaryDraft as draft } from './draft.svelte';
  import Icon from '../../shared/ui/Icon.svelte';
  const api = useDesktopApi();
  const rules = useNativeSnapshot(
    'dictionary.editor.snapshot',
    editorSnapshot,
    'dictionary.changed',
  );
  const phonetics = useNativeSnapshot(
    'dictionary.phonetics.snapshot',
    dictionaryOptionSnapshot,
    'dictionary.phonetics.changed',
  );
  let entry = $state(''),
    entryMessage = $state(''),
    message = $state(''),
    saved = $state(false),
    busy = $state(false);
  let ready = $derived(!!rules.value && !rules.failed);
  function resetDraft(value = rules.value) {
    if (!value) return;
    draft.rules = value;
    draft.text = value.text;
    draft.dirty = false;
  }
  $effect(() => {
    if (!draft.dirty && rules.value) resetDraft(rules.value);
  });
  function edited(value: string) {
    draft.text = value;
    draft.dirty = draft.text !== draft.rules?.text;
    saved = false;
    message = '';
  }
  async function update(change: (base: EditorSnapshot) => Promise<void>, adding = false) {
    if (!draft.rules || !rules.value || busy) return;
    const report = (text: string) => {
      if (adding) entryMessage = text;
      else message = text;
    };
    report('');
    message = '';
    saved = false;
    if (rules.value.revision !== draft.rules.revision) {
      report('Словарь изменился. Скопируйте нужные строки и нажмите «Сбросить».');
      return;
    }
    busy = true;
    try {
      await change(draft.rules);
    } catch (error) {
      await rules.refresh();
      report(
        error instanceof InputError
          ? error.message
          : 'Не удалось сохранить изменения. Введённый текст остался на экране.',
      );
    } finally {
      busy = false;
    }
  }
  class InputError extends Error {}
  async function write(base: EditorSnapshot, text: string) {
    const next = await api.invoke('dictionary.saveText', { ...base, text });
    rules.accept(next);
    return next;
  }
  function save() {
    return update(async (base) => {
      resetDraft(await write(base, draft.text));
      saved = true;
    });
  }
  function quickAdd() {
    return update(async (base) => {
      let text, unsaved;
      try {
        text = addEntry(base.text, entry);
        unsaved = draft.dirty ? addEntry(draft.text, entry) : text;
      } catch (e) {
        throw new InputError((e as Error).message);
      }
      if (text === base.text && unsaved === draft.text) {
        entryMessage = 'Такая запись уже есть в словаре.';
        return;
      }
      const next = text === base.text ? base : await write(base, text);
      draft.rules = next;
      draft.text = unsaved;
      draft.dirty = unsaved !== next.text;
      entry = '';
      entryMessage = next.enabled
        ? 'Добавлено в словарь.'
        : 'Добавлено. Включите словарь, чтобы применять замены.';
    }, true);
  }
  function toggleDictionary(control: HTMLInputElement) {
    const enabled = control.checked;
    return update(async (base) => {
      const next = await write({ ...base, enabled }, base.text);
      draft.rules = next;
    }).finally(() => {
      control.checked = !!rules.value?.enabled;
    });
  }
  async function togglePhonetics(control: HTMLInputElement) {
    if (!phonetics.value || busy) return;
    busy = true;
    message = '';
    try {
      phonetics.accept(
        await api.invoke('dictionary.setPhonetics', {
          ...phonetics.value,
          enabled: control.checked,
        }),
      );
    } catch {
      await phonetics.refresh();
      message = 'Не удалось применить настройку.';
    } finally {
      control.checked = !!phonetics.value?.enabled;
      busy = false;
    }
  }
</script>

{#if rules.failed || phonetics.failed}
  <p class="notice" role="alert">
    Не удалось загрузить настройки словаря.
    <button onclick={() => Promise.all([rules.refresh(), phonetics.refresh()])}>Повторить</button>
  </p>
{/if}
{#if draft.rules}
  <section class="surface">
    <label class="setting-row"
      ><strong>Использовать словарь замен</strong>
      <input
        type="checkbox"
        role="switch"
        checked={rules.value?.enabled}
        disabled={busy || !ready}
        onchange={(e) => toggleDictionary(e.currentTarget)}
      /></label
    >
    <label class="setting-row"
      ><span
        ><strong>Узнавать названия на латинице по звучанию</strong>
        <small>Добавьте нужное написание. Говорун попробует узнать название по звучанию в русской диктовке.</small></span
      >
      <input
        type="checkbox"
        role="switch"
        checked={phonetics.value?.enabled}
        disabled={busy || !ready || !rules.value?.enabled || !phonetics.value || phonetics.failed}
        onchange={(e) => togglePhonetics(e.currentTarget)}
      /></label
    >
  </section>
  <section class="surface">
    <h2>Словарь</h2>
    <form
      class="entry-form"
      onsubmit={(e) => {
        e.preventDefault();
        void quickAdd();
      }}
    >
      <input
        bind:value={entry}
        oninput={() => { entryMessage = ''; }}
        aria-label="Слово или замена"
        placeholder="Название или исходное = замена"
        required
        disabled={busy || !ready}
      />
      <button class="primary" type="submit" disabled={busy || !ready || !entry.trim()}>
        Добавить
      </button>
    </form>
    {#if entryMessage}<p class="entry-status" role="status">{entryMessage}</p>{/if}
    <p class="sync-note">После входа в аккаунт словарь синхронизируется между устройствами.</p>
    <textarea
      aria-label="Замены и термины"
      spellcheck="false"
      value={draft.text}
      oninput={(e) => edited(e.currentTarget.value)}
      disabled={busy || !ready}></textarea>
    <div class="editor-actions">
      <span role="status">
        {#if draft.dirty}Есть несохранённые изменения
        {:else if saved}{rules.value?.enabled ? 'Сохранено' : 'Сохранено. Словарь выключен.'}{/if}
      </span>
      <button
        onclick={() => {
          resetDraft();
          message = '';
          saved = false;
        }}
        disabled={busy || !ready || !draft.dirty}
      >
        <Icon name="ph_arrow_counter_clockwise" size={14} />Сбросить</button
      >
      <button class="primary" onclick={save} disabled={busy || !ready || !draft.dirty}>
        <Icon name="ph_check" size={14} />{busy ? 'Сохраняем…' : 'Сохранить'}</button
      >
    </div>
    {#if message}<p class="notice" role="status">{message}</p>{/if}
  </section>
  <section class="surface">
    <h2>Формат</h2>
    <div class="example">
      <code>Orbit=Orbit</code>
      <p>Название для замены по звучанию</p>
    </div>
    <div class="example">
      <code>говорун = Говорун</code>
      <p>Заменить слово</p>
    </div>
    <div class="example">
      <code>ну вот =</code>
      <p>Удалить выражение</p>
    </div>
  </section>
{:else if rules.loading || phonetics.loading}<p role="status">Загружаем словарь…</p>{/if}

<style>
  .setting-row small {
    display: block;
  }
  .entry-form {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-top: 12px;
  }
  .entry-form input {
    flex: 1;
    min-width: 0;
  }
  .entry-status {
    margin: 8px 0 0;
    color: var(--secondary);
  }
  .sync-note {
    margin-top: 16px;
  }
  textarea {
    min-height: 220px;
    width: 100%;
    resize: vertical;
    font-family: ui-monospace, monospace;
    font-size: 12px;
    line-height: 1.6;
  }
  .editor-actions {
    display: flex;
    align-items: center;
    gap: 8px;
    margin: 12px 0;
  }
  .editor-actions span {
    margin-right: auto;
    font-size: 11px;
  }
  .example {
    display: flex;
    justify-content: space-between;
    gap: 20px;
    padding: 12px 0;
    border-bottom: 1px solid var(--stroke);
  }
  .example:last-child {
    border: 0;
    padding-bottom: 0;
  }
  .example code {
    font-size: 12px;
  }
</style>
