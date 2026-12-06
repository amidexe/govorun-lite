<script lang="ts">
  import type { DictationSnapshot } from './model';
  import type { RuntimeSnapshot, WaylandShortcut } from './runtime';
  import Icon from '../../shared/ui/Icon.svelte';
  let {
    permissions,
    platform,
    waylandShortcut,
    busy,
    onopen,
    onrefresh,
  }: {
    permissions: DictationSnapshot['permissions'];
    platform: RuntimeSnapshot['platform'] | undefined;
    waylandShortcut?: WaylandShortcut;
    busy: boolean;
    onopen: (permission: 'microphone' | 'accessibility') => void;
    onrefresh: () => Promise<void>;
  } = $props();
  let shortcutReady = $derived(waylandShortcut ? waylandShortcut.state === 'registered' : permissions.accessibility);
  $effect(() => {
    if (permissions.microphone === 'authorized' && shortcutReady) return;
    const timer = window.setInterval(() => {
      if (document.visibilityState === 'visible') void onrefresh();
    }, 2000);
    return () => window.clearInterval(timer);
  });
  let microphoneDetail = $derived(
    permissions.microphone === 'authorized'
      ? 'Запись голоса разрешена'
      : permissions.microphone === 'notDetermined'
        ? 'Нужно разрешить запись голоса'
        : permissions.microphone === 'restricted'
          ? 'Доступ ограничен системой. Проверьте системные ограничения.'
          : 'Разрешите запись голоса в системных настройках.',
  );
  const shortcutDetails = {
    checking: 'Проверяем системные сочетания.',
    unsupported: 'Эта версия рабочей среды не предоставляет системные сочетания для приложений.',
    available: 'Добавьте сочетание в системном диалоге.',
    pending: 'Подтвердите сочетание в системном диалоге.',
    failed: 'Не удалось подключить сочетание.',
  };
</script>

<div class="permission-row">
  <span class:success={permissions.microphone === 'authorized'}
    ><Icon
      name={permissions.microphone === 'authorized'
        ? 'ph_check_circle_fill'
        : 'ph_warning_circle_fill'}
    /></span
  >
  <div>
    <strong>Микрофон</strong>
    <p>{microphoneDetail}</p>
    {#if permissions.microphone !== 'authorized'}<button
        disabled={busy}
        onclick={() => onopen('microphone')}
        >{permissions.microphone === 'notDetermined'
          ? 'Разрешить микрофон'
          : 'Открыть настройки микрофона'}</button
      >{/if}
  </div>
</div>
<div class="permission-row">
  <span class:success={shortcutReady}
    ><Icon
      name={shortcutReady ? 'ph_check_circle_fill' : 'ph_warning_circle_fill'}
    /></span
  >
  <div>
    <strong>{platform === 'linux' ? 'Горячая клавиша' : 'Специальные возможности'}</strong>
    {#if waylandShortcut}
      <p>{waylandShortcut.state === 'registered' ? waylandShortcut.label : shortcutDetails[waylandShortcut.state]}</p>
      {#if waylandShortcut.state === 'available' || waylandShortcut.state === 'failed'}
        <button disabled={busy} onclick={() => onopen('accessibility')}>Настроить горячую клавишу</button>
      {/if}
    {:else}<p>
      {platform === 'linux'
        ? permissions.accessibility ? 'Доступна' : 'Пока недоступна в этой сессии.'
        : permissions.accessibility
        ? 'Доступ разрешён'
        : 'Для горячей клавиши и вставки текста. Разрешите Говоруну универсальный доступ и мониторинг ввода в системных настройках.'}
    </p>
    {#if platform !== 'linux' && !permissions.accessibility}<button disabled={busy} onclick={() => onopen('accessibility')}
        >Открыть специальные возможности</button
      >{/if}
    {/if}
  </div>
</div>

<style>
  .permission-row {
    display: flex;
    gap: 10px;
    padding: 12px 0;
  }
  .permission-row + .permission-row {
    border-top: 1px solid var(--stroke);
  }
  .permission-row p {
    margin-top: 4px;
  }
  .permission-row button {
    margin-top: 8px;
  }
</style>
