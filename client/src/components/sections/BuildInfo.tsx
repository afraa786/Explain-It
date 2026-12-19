import Section from './Section';

interface BuildInfoProps {
  buildTool: string;
  javaVersion: string;
  springBootVersion: string;
}

export default function BuildInfo({
  buildTool,
  javaVersion,
  springBootVersion,
}: BuildInfoProps) {
  return (
    <Section title="Build Info">
      <div className="space-y-4">
        <div>
          <span className="text-[#bdadb2] text-sm">Build Tool:</span>
          <p className="text-[#f5eef0] font-mono">{buildTool}</p>
        </div>
        <div>
          <span className="text-[#bdadb2] text-sm">Java Version:</span>
          <p className="text-[#f5eef0] font-mono">{javaVersion}</p>
        </div>
        <div>
          <span className="text-[#bdadb2] text-sm">Spring Boot Version:</span>
          <p className="text-[#f5eef0] font-mono">{springBootVersion}</p>
        </div>
      </div>
    </Section>
  );
}
