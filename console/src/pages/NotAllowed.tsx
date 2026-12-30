import { Link } from 'react-router'
import { PageHeader } from '../components/PageHeader.tsx'

/** Instead of a page that this person's role does not include. */
export default function NotAllowed() {
  return (
    <section>
      <PageHeader title="Your role does not include this page" text="Ask an administrator if you need it." />
      <Link className="button" to="/">
        Back to the overview
      </Link>
    </section>
  )
}
