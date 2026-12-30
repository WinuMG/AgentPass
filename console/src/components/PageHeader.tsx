import type { ReactNode, Ref } from 'react'
import { Link } from 'react-router'

interface PageHeaderProps {
  title: string
  /** One plain sentence: what this page is for. */
  text?: string
  back?: { to: string; label: string }
  /** The page's main button. */
  action?: ReactNode
  /** To move the focus to the title. */
  titleRef?: Ref<HTMLHeadingElement>
}

export function PageHeader({ title, text, back, action, titleRef }: PageHeaderProps) {
  return (
    <header className="page-header">
      <title>{`${title} · AgentPass Console`}</title>
      <div>
        {back && (
          <p className="back">
            <Link to={back.to}>← {back.label}</Link>
          </p>
        )}
        <h1 ref={titleRef} tabIndex={titleRef ? -1 : undefined}>
          {title}
        </h1>
        {text && <p className="muted">{text}</p>}
      </div>
      {action}
    </header>
  )
}
