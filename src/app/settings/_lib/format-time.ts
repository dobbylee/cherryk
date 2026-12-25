const dateFormat = new Intl.DateTimeFormat("en-US", { dateStyle: "medium" });
const timeFormat = new Intl.DateTimeFormat("en-US", {
  dateStyle: "medium",
  timeStyle: "short",
});

export function formatDate(instant: string) {
  return dateFormat.format(new Date(instant));
}

export function formatDateTime(instant: string) {
  return timeFormat.format(new Date(instant));
}
