import type { CostDisplay } from '../costDisplay';

interface Props {
  cost: CostDisplay;
}

/** One total, in the colour its amount and its payer give it, with the words in the tooltip. */
export default function CostText({ cost }: Props) {
  return (
    <span className={`cost cost-${cost.tone}`} title={cost.title}>
      {cost.text}
    </span>
  );
}
