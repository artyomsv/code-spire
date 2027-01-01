/** The tools of a check that is saved or approved, by id. None is the agent image of the build. */
export default function ToolChips({ tools }: { tools: string[] }) {
  if (tools.length === 0) return <span className="tool-none">agent image</span>;
  return <span className="tool-tags">{tools.map(id => <span key={id} className="tool-tag">{id}</span>)}</span>;
}
