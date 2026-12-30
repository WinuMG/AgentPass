/**
 * "2027-01-11T10:00:00+05:30" as a person reads it: the clinic's own day and time, whatever time zone the phone is in.
 * The text is taken as it is, because this is what the token will carry.
 */
export function clinicTime(startsAt: string): { day: string; time: string; offset: string } {
  const [date = '', rest = ''] = startsAt.split('T')
  const day = new Date(`${date}T00:00:00Z`).toLocaleDateString('en-GB', {
    weekday: 'long',
    day: 'numeric',
    month: 'long',
    year: 'numeric',
    timeZone: 'UTC',
  })
  // en-GB writes "Monday 11 January 2027"; the comma makes the weekday easier to see.
  return { day: day.replace(/^(\w+),? /, '$1, '), time: rest.slice(0, 5), offset: rest.slice(8) }
}
