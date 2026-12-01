export function addEntry(text: string, input: string): string {
  const value = input.trim();
  const equal = value.indexOf('=');
  const replacement = equal >= 0;
  const name = replacement ? value.slice(equal + 1).trim() : value;
  const from = replacement ? value.slice(0, equal).trim() : name;
  if (replacement && !from) throw new Error('Перед знаком «=» укажите исходный текст.');
  if (
    (!name && !replacement) ||
    /\p{Cc}/u.test(name) ||
    name.includes(' → ') ||
    [...name].length > 500
  )
    throw new Error('Введите название или замену длиной до 500 символов в одной строке.');
  if (
    from.startsWith('#') ||
    /[=\p{Cc}]/u.test(from) ||
    from.includes(' → ') ||
    [...from].length > 500 ||
    from.split(',').some((word) => !word.trim())
  )
    throw new Error(
      replacement
        ? 'Укажите исходный текст без знака «=» и пустых вариантов.'
        : 'Укажите название или введите правило в формате «исходное = замена».',
    );
  if (!replacement && from.includes(','))
    throw new Error('Для нескольких вариантов используйте формат «вариант, вариант = замена».');

  const pending = new Map(
    from.split(',').map((word) => [word.trim().toLowerCase(), word.trim()]),
  );
  let hasName = false;
  let count = 0;
  for (const line of text.split(/\r\n|\r|\n/u)) {
    const rule = line.trim();
    if (!rule || rule.startsWith('#')) continue;
    const separator = rule.includes(' → ') ? ' → ' : '=';
    const i = rule.indexOf(separator);
    const aliases = (i < 0 ? rule : rule.slice(0, i))
      .split(',')
      .map((word) => word.trim())
      .filter(Boolean);
    const to = i < 0 ? '' : rule.slice(i + separator.length).trim();
    count += aliases.length;
    for (const alias of aliases) {
      const key = alias.toLowerCase();
      if (!pending.has(key)) continue;
      if (to !== name) throw new Error('Для этого текста уже задана другая замена.');
      pending.delete(key);
    }
    if (to === name) hasName = true;
  }
  if (!pending.size || (!replacement && hasName)) return text;
  const nl = text.match(/\r\n|\r|\n/u)?.[0] ?? '\n';
  const end = text && !/[\r\n]$/u.test(text) ? nl : '';
  const aliases = [...pending.values()].join(',');
  const line = replacement ? (aliases + ' = ' + name).trimEnd() : name + '=' + name;
  const updated = text + end + line;
  if (count + pending.size > 5000 || new TextEncoder().encode(updated).length > 245760)
    throw new Error('Словарь слишком велик. Сократите число или длину правил.');
  return updated;
}
