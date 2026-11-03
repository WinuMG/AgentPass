type Props = {
  title: string
  description: string
  week: number
}

// Stand-in for a console page until its Admin API endpoint exists.
export default function Placeholder({ title, description, week }: Props) {
  return (
    <section>
      <h1>{title}</h1>
      <p>{description}</p>
      <p className="muted">Planned for week {week} of the build plan.</p>
    </section>
  )
}
