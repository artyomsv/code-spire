/** The tools of a check that is saved or approved, as {@link shownTools} names them. None is the agent image of the build. */
export default function ToolChips({ tools }: { tools: string[] }) {
  if (tools.length === 0) return <span className="tool-none">agent image</span>;
  return <span className="tool-tags">{tools.map((name, index) => <span key={index} className="tool-tag">{name}</span>)}</span>;
}
