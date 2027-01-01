import type { ToolOffer } from './toolRules';

/** Test fixture only: tools that no catalog has. */
const offer = (id: string, name: string, group: string, kind: string, needs: string[] = [], fault: string | null = null): ToolOffer =>
  ({ id, name, label: `${name}.0.1`, group, kind, needs, fault });
export const TEST_TOOLS: ToolOffer[] = [
  offer('test-jdk21', 'TEST JDK 21', 'Java', 'JDK'), offer('test-jdk25', 'TEST JDK 25', 'Java', 'JDK', [], 'TEST fault sentence.'),
  offer('test-maven', 'TEST Maven', 'Java', 'MAVEN', ['JDK']),
  offer('test-node', 'TEST Node', 'Node', 'NODE'), offer('test-yarn', 'TEST Yarn', 'Node', 'YARN', ['NODE']),
];
