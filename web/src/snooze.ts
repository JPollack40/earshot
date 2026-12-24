/**
 * Snooze: a New Episode leaves the list and comes back on the morning you chose. The phone uses the same rule
 * (data/Snooze.kt), checked by shared/test-vectors/snooze.json.
 */
export const SNOOZE_HOUR = 6;

/** The choices on [weekday] (1 = Monday ... 7 = Sunday): two that fall on the same day are offered once. */
export function snoozeChoices(weekday: number): { label: string; days: number }[] {
  const daysTo = (d: number) => (d - weekday + 7) % 7;
  const out = [{ label: "Tomorrow", days: 1 }];
  const saturday = daysTo(6);
  if (saturday > 1) out.push({ label: "Saturday", days: saturday });
  const monday = daysTo(1) || 7;
  if (monday > 1) out.push({ label: "Next week (Monday)", days: monday });
  return out;
}

export const weekdayOf = (d: Date) => d.getDay() || 7;

/** [days] days after [now]'s date, at 6 AM local time. */
export const snoozeUntil = (now: Date, days: number) => new Date(now.getFullYear(), now.getMonth(), now.getDate() + days, SNOOZE_HOUR).getTime();
