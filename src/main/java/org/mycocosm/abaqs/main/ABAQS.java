package org.mycocosm.abaqs.main;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import org.apache.commons.lang3.mutable.MutableBoolean;
import org.apache.commons.lang3.mutable.MutableDouble;
import org.apache.commons.lang3.mutable.MutableInt;
import org.mycocosm.abaqs.compare_tracks.FeaturePair;
import org.mycocosm.abaqs.compare_tracks.FeatureTrack;
import org.mycocosm.abaqs.compare_tracks.FeatureTrackType;
import org.mycocosm.abaqs.compare_tracks.TrackNameAndType;
import org.mycocosm.abaqs.compare_tracks.TrackToTrackMapping;
import org.mycocosm.abaqs.main.MapperDefinitionsFactory.FastaRecordIdMapper;
import org.mycocosm.abaqs.main.MapperDefinitionsFactory.Gff3RecordIdMapper;
import org.mycocosm.framework.biology.MaskerFunction;
import org.mycocosm.framework.cli.BatchHelper;
import org.mycocosm.framework.cli.BatchRunnableCli;
import org.mycocosm.framework.cli.CliOption;
import org.mycocosm.framework.cli.ErrorExitException;
import org.mycocosm.framework.collections.BinnedCollection;
import org.mycocosm.framework.collections.CollectionsHelper;
import org.mycocosm.framework.collections.SetsCompareResult;
import org.mycocosm.framework.comparators.StandardComparatorsHelper;
import org.mycocosm.framework.fasta.FastaFile;
import org.mycocosm.framework.fasta.Scaffold;
import org.mycocosm.framework.fasta.SequenceType;
import org.mycocosm.framework.fasta.SimpleFastaSequenceWithId;
import org.mycocosm.framework.fasta.SimpleFastaSequenceWithIdAndExtra;
import org.mycocosm.framework.io.FilesHelper;
import org.mycocosm.framework.io.IoHelper;
import org.mycocosm.framework.io.PathFilter;
import org.mycocosm.framework.logger.LoggerFactory;
import org.mycocosm.framework.logger.LoggerHelper;
import org.mycocosm.framework.text.PatternHelper;
import org.mycocosm.framework.text.TextHelper;
import org.mycocosm.framework.utils.ExceptionsHelper;
import org.mycocosm.gff3.GFF3Data;
import org.mycocosm.gff3.Gff3Record;
import org.mycocosm.gff3.Gff3RecordCategory;
import org.mycocosm.gff3.Gff3RecordFilter;
import org.mycocosm.gff3.Gff3RecordFilteringResult;
import org.mycocosm.gff3.Gff3Type;
import org.mycocosm.gff3.GffParserSupport;
import org.mycocosm.ncbi.GeneCode;
import org.mycocosm.ncbi.GeneCode.TranslationResult;
import org.mycocosm.ncbi.GeneCodeHelper;
import org.mycocosm.sequence.SequenceHelper;
import org.mycocosm.sequence.SequenceValidateOption;
import org.mycocosm.sequence.SequenceHelper.StopCodonsRemove;

/*
 * IS 2026-09-04
Update the default PLD to the one attached. DONE

Automatic cleaning of the data. 
- Can we provide either a list of TE models or a cleaned version without TE proteins?
- Can we also include a 1 gene per locus cleaning. i.e: select only the longest model.

Can it read gtf? Else, I will write to the reviewer that users can use gffread to convert gtf to gff3.

Use Neucr2 as test case

 */

/*
--input-gff /scratch/abaqs/Aalte1_ExternalModels_2026-03-05.gff3.gz
--input-domains /scratch/abaqs/Aalte1_GeneCatalog_proteins_20190828_IPR.tab.gz
--busco-data C:99.3%[S:98.9%,D:0.4%],F:0.3%,M:0.4%,n:758
 */
public class ABAQS implements BatchRunnableCli {

	// scaffold_1	Genemark4	gene	14	859	0	-	.	ID=gene_2980;feature_name=gm4.1_g;Name=gene-jgi|Nitpal1|1302658;portal_id=Nitpal1;product=hypothetical protein;proteinId=1302658;transcriptId=1303014
//	public static final String DEFAULT_GFF3_TO_PROTEIN_ID_MAPPER = "attributes:proteinId:.*->{0}"; 
	public static final String DEFAULT_GFF3_TO_PROTEIN_ID_MAPPER = "id:"; 
	// >jgi|Nitpal1|781|CE780_67 proteinId=781 transcriptId=781
	public static final String DEFAULT_PROTEIN_FASTA_TO_PROTEIN_ID_MAPPER = ".+proteinId\\s*=\\s*(\\d+).*->{1}"; 
	// P51587  14086411a2cdf1c4cba63020e1622579    3418    Pfam    PF09103 BRCA2, oligonucleotide/oligosaccharide-binding, domain 1    2670    2799    7.9E-43 T   15-03-2013
	public static final Pattern DEFAULT_DOMAINS_MAPPER = Pattern.compile("(?<id>\\S+)\\s+.*\\s+\\w*Pfam\\s+(?<domain>[a-z]+\\d+).*\\s+.*", Pattern.CASE_INSENSITIVE);
	public static final int DEFAULT_GENE_CODE = GeneCode.DEFAULT_GENE_CODE; 
	public static final double DEFAULT_ISOFORMS_MIN_OVERLAP = 0.25;
	public static final MaskerFunction DEFAULT_MASKER_FUNCTION = MaskerFunction.TO_LOWER_CASE;
	public static final double DEFAULT_NO_DOMAINS_CDS_MASKED_CUTOFF = 0.20;
	public static final double DEFAULT_SUSPECTED_DOMAINS_CDS_MASKED_CUTOFF = 0.90;
	public static final int DEFAULT_PROTEIN_LENGTCH_BINNING = 5;

	public static final CliOption<Path> INPUT_GFF3 = CliOption.requiredPathWithArgument("ig", "input-gff", "(required) path to the input gff3 or gtf file, type is detected by the file name extention");
	public static final CliOption<Path> INPUT_SCAFFOLFS_FASTA = CliOption.optionalPathWithArgument("is", "input-scaffolds-fasta", "(recomended/required) assembly fasta file path, may be ommitted if the gff3 input file has embedded scaffolds fasta");
	public static final CliOption<Path> BUSCO_DATA_FILE = CliOption.optionalPathWithArgument("ibf", "busco-data-file", "(recomended) path to the busco data file, using native busco output format");
	public static final CliOption<String> BUSCO_DATA = CliOption.optionalStringWithArgument("ib", "busco-data", "(recomended if -ibf is not provided) busco data, like 'C:99.3%[S:98.9%,D:0.4%],F:0.3%,M:0.4%,n:758', if ommitted \"ideal\" BUSCO is assumed");
	public static final CliOption<String> BUSCO_COMMAND_LINE = CliOption.optionalStringWithArgument("bcl", "busco-command-line", "(optional) Command line to run BUSCO, if presented and no BUSCO data provided, will be used to run BUSCO analisys");
	public static final CliOption<Pattern> DOMAINS_MAPPER = CliOption.optionalPatternWithArgument("md", "domains-protein-id-mapper", "(recomended) mapper for protein id and domains in domains records, default='"+DEFAULT_DOMAINS_MAPPER+"'. See --input-domains and --input-proteins-fasta",DEFAULT_DOMAINS_MAPPER);
	public static final CliOption<Path> INPUT_DOMAINS = CliOption.optionalPathWithArgument("id", "input-domains", "(recomended if -md is not used) input domains data file path, important note: used together with --domains-protein-id-mapper option to parse the input domains file");
	public static final CliOption<String> INTERPRO_COMMAND_LINE = CliOption.optionalStringWithArgument("icl", "interpro-command-line", "(optional) Command line to run Interpro, if presented and no interpro data provided, will be used to run Interpro analisys");
	public static final CliOption<String> GFF3_PROTEIN_ID_MAPPER = CliOption.optionalStringWithArgument("mg", "gff3-protein-id-mapper", "(optional) mapper for protein id in gff3 records, default='"+DEFAULT_GFF3_TO_PROTEIN_ID_MAPPER+"' , meaning use proteinId attribute for gene record. Used in connection to --input-proteins-fasta",DEFAULT_GFF3_TO_PROTEIN_ID_MAPPER);
	public static final CliOption<String> PROTEIN_FASTA_PROTEIN_ID_MAPPER = CliOption.optionalStringWithArgument("mp", "protein-fasta-protein-id-mapper", "(optional) mapper for protein id in protein fasta records, default='"+DEFAULT_PROTEIN_FASTA_TO_PROTEIN_ID_MAPPER+"'",DEFAULT_PROTEIN_FASTA_TO_PROTEIN_ID_MAPPER);
	public static final CliOption<Path> INPUT_PROTEINS_FASTA = CliOption.optionalPathWithArgument("ip", "input-proteins-fasta", "(optional) input proteins fasta file path, if ommitted then ABAQS will translate genes data into aminoacids using provided gene translation table id (--gene-code)");
	public static final CliOption<Path> OUTPUT_PROTEINS_FASTA = CliOption.optionalPathWithArgument("op", "output-proteins-fasta", "(optional) output proteins fasta file path, if provided protein fasta file will be saved with ether provided protein sequences and id mapper, or with internally translated protein sequences");
	public static final CliOption<Integer> GENE_CODE = CliOption.optionalIntegerWithArgument("g", "gene-code", "(optional), NCBI gene code id to be used for translation, if needed, default="+DEFAULT_GENE_CODE,DEFAULT_GENE_CODE);
	public static final CliOption<Path> GENE_CODE_FILE = CliOption.optionalPathWithArgument("igc", "gene-code-input-file", "(optional) gene code input file (gc.prt), if missing internal copy will be used, see --gene-code");
	public static final CliOption<Path> REFERENCE_PROTEINS_LENGTH_INPUT_FILE = CliOption.optionalPathWithArgument("ilr", "reference-protein-lengths-input-file", "(optional) reference protein length distribution file, if missing internal reference will be used");
	public static final CliOption<Double> ISOFORMS_MIN_OVERLAP = CliOption.optionalDoubleWithArgument("io", "isoforms-min-overlap", "(optional) minimum overlap to detect genes isoforms by coding positions, default="+DEFAULT_ISOFORMS_MIN_OVERLAP,DEFAULT_ISOFORMS_MIN_OVERLAP);
	public static final CliOption<Path> SUSPECTED_TE_INPUT_FILE = CliOption.optionalPathWithArgument("ise", "suspected-te-input-file", "(optional) suspected transposable elements pfam domains input file, if missing internal list will be used");
	public static final CliOption<Path> TE_INPUT_FILE = CliOption.optionalPathWithArgument("ite", "te-input-file", "(optional) transposable elements pfam domains input file, if missing internal list will be used");
	public static final CliOption<String> MASKER_FUNCTION = CliOption.optionalStringWithArgument("mf", "masker-function", "(optional) masker function used to detect repeatmasled parts of scaffold sequence, used in TE computation, see --no-domain-masked-cutoff and --suspected-domain-masked-cutoff, default='"+DEFAULT_MASKER_FUNCTION.id()+"'",DEFAULT_MASKER_FUNCTION.id());
	public static final CliOption<Double> NO_DOMAINS_CDS_MASKED_CUTOFF = CliOption.optionalDoubleWithArgument("ndc", "no-domain-masked-cutoff", "(optional) masked CDS cutoff for TE detection with no Pfam domains, NaN mean not used, default="+DEFAULT_NO_DOMAINS_CDS_MASKED_CUTOFF,DEFAULT_NO_DOMAINS_CDS_MASKED_CUTOFF);
	public static final CliOption<Path> OUTPUT_RESULTS = CliOption.optionalPathWithArgument("o", "output", "(optional) path for the results file, default will print to the console");
	public static final CliOption<Integer> FASTA_WIDTH = CliOption.optionalIntegerWithArgument("fw", "fasta-width", "(optional output parameter) fasta output width, default="+SequenceHelper.DEFAULT_FASTA_WIDTH+". Used ONLY to produce fasta data embedded into the GFF3 output file, see --output-gff",SequenceHelper.DEFAULT_FASTA_WIDTH);
	public static final CliOption<Path> OUTPUT_GFF3 = CliOption.optionalPathWithArgument("og", "output-gff", "(optional) gff3 or gtf output path, will produce POST-filtering gff or gtf output file, type detected by the file extention");
	public static final CliOption<Integer> PROTEIN_LENGTCH_BINNING = CliOption.optionalIntegerWithArgument("plb", "protein-length-binning", "(optional) protein length distribution binning, default="+DEFAULT_PROTEIN_LENGTCH_BINNING,DEFAULT_PROTEIN_LENGTCH_BINNING);
	public static final CliOption<Double> SUSPECTED_DOMAINS_CDS_MASKED_CUTOFF = CliOption.optionalDoubleWithArgument("sdc", "suspected-domain-masked-cutoff", "(optional) masked CDS cutoff for TE detection with suspected TE Pfam domains, NaN mean always TE, default="+DEFAULT_SUSPECTED_DOMAINS_CDS_MASKED_CUTOFF,DEFAULT_SUSPECTED_DOMAINS_CDS_MASKED_CUTOFF);
	public static final CliOption<Boolean> VERBOSE = CliOption.optionalBooleanNoArgument("v", "verbose", "(optional) produce verbose output");
	public static final CliOption<Path> VERBOSE_OUTPUT_FOLDER = CliOption.optionalPathWithArgument("vo", "verbose-output-folder", "(optional) output folder for verbose output, will save supplemental data during computation  in that folder");
	public static final CliOption<Path> WORKING_DIR = CliOption.optionalPathWithArgument("wd", "working-dir", "(optional) working directory for use in process of computations, default to current", null);

	private final Logger logger;

	public static final String VERSION = "1.0"; 


	private ABAQS(Logger logger) {
		this.logger = logger;
	}

	public static void main(String[] args) throws ParseException {
		BatchHelper.runCli(new ABAQS(LoggerFactory.getLogger(ABAQS.class)), args);
	}

	@Override
	public Options buildOptions() {
		return CliOption.buildCliOptions(INPUT_GFF3,INPUT_SCAFFOLFS_FASTA,BUSCO_DATA_FILE,BUSCO_DATA,DOMAINS_MAPPER,INPUT_DOMAINS,GFF3_PROTEIN_ID_MAPPER,PROTEIN_FASTA_PROTEIN_ID_MAPPER,INPUT_PROTEINS_FASTA,OUTPUT_PROTEINS_FASTA,GENE_CODE,GENE_CODE_FILE,
				REFERENCE_PROTEINS_LENGTH_INPUT_FILE,ISOFORMS_MIN_OVERLAP,SUSPECTED_TE_INPUT_FILE,TE_INPUT_FILE,MASKER_FUNCTION,NO_DOMAINS_CDS_MASKED_CUTOFF,OUTPUT_RESULTS,FASTA_WIDTH,OUTPUT_GFF3,PROTEIN_LENGTCH_BINNING,SUSPECTED_DOMAINS_CDS_MASKED_CUTOFF,
				VERBOSE,VERBOSE_OUTPUT_FOLDER,WORKING_DIR,INTERPRO_COMMAND_LINE,BUSCO_COMMAND_LINE);
	}

	@Override
	public void runBatch(CommandLine options) {
		boolean verbose = VERBOSE.getOptionValue(options);
		Path verboseOutput = VERBOSE_OUTPUT_FOLDER.getOptionValue(options);
		Path inputGff3 = INPUT_GFF3.getOptionValue(options);
		Path inputScaffoldsFasta = INPUT_SCAFFOLFS_FASTA.getOptionValue(options);
		Path inputProteinsFasta = INPUT_PROTEINS_FASTA.getOptionValue(options);
		Path outputProteinsFasta = OUTPUT_PROTEINS_FASTA.getOptionValue(options);
		Path inputDomains = INPUT_DOMAINS.getOptionValue(options);
		Path outputResults = OUTPUT_RESULTS.getOptionValue(options);
		Path outputGff3 = OUTPUT_GFF3.getOptionValue(options);
		int fastaWidth = FASTA_WIDTH.getOptionValue(options);
		int geneCode = GENE_CODE.getOptionValue(options);
		Path geneCodeFile = GENE_CODE_FILE.getOptionValue(options);
		Gff3RecordIdMapper gff3ProteinIdMapper = new MapperDefinitionsFactory.Gff3RecordIdMapper(GFF3_PROTEIN_ID_MAPPER.getOptionValue(options));
		FastaRecordIdMapper proteinFastaProteinIdMapper = new MapperDefinitionsFactory.FastaRecordIdMapper(PROTEIN_FASTA_PROTEIN_ID_MAPPER.getOptionValue(options));
		Pattern domainsProteinMapper = DOMAINS_MAPPER.getOptionValue(options);
		double isoformsMinimumOverlap = ISOFORMS_MIN_OVERLAP.getOptionValue(options);
		String buscoDataString = BUSCO_DATA.getOptionValue(options); 
		Path buscoDataFile = BUSCO_DATA_FILE.getOptionValue(options); 
		MaskerFunction maskerFunction = MaskerFunction.of(MASKER_FUNCTION.getOptionValue(options));
		Path teInputFile = TE_INPUT_FILE.getOptionValue(options); 
		Path suspectedTeInputFile = SUSPECTED_TE_INPUT_FILE.getOptionValue(options); 
		Path referenceProteinLengthDistributionFile = REFERENCE_PROTEINS_LENGTH_INPUT_FILE.getOptionValue(options);
		double noDomainCDSMaskedCutoff = NO_DOMAINS_CDS_MASKED_CUTOFF.getOptionValue(options);
		double suspectedDomainCDSMaskedCutoff = SUSPECTED_DOMAINS_CDS_MASKED_CUTOFF.getOptionValue(options);
		int proteinLengthBinning = PROTEIN_LENGTCH_BINNING.getOptionValue(options);
		Path workingDir = WORKING_DIR.getOptionValue(options);
		if (workingDir==null) {
			String tmpDir = System.getenv("TMPDIR");
			if (tmpDir!=null) {
				workingDir = Path.of(tmpDir);
			} else {
				workingDir = Path.of(".");
			}
		}
		String interproCommand = INTERPRO_COMMAND_LINE.getOptionValue(options);
		String buscoCommand = BUSCO_COMMAND_LINE.getOptionValue(options);

		try {
			processInput(
					logger, 
					inputGff3,
					outputResults,
					outputGff3, 
					verbose,
					verboseOutput,
					inputScaffoldsFasta, 
					inputProteinsFasta,
					outputProteinsFasta,
					inputDomains, 
					gff3ProteinIdMapper, 
					proteinFastaProteinIdMapper, 
					domainsProteinMapper, 
					fastaWidth, 
					geneCode,
					geneCodeFile,
					isoformsMinimumOverlap,
					buscoDataString,
					buscoDataFile,
					maskerFunction,
					teInputFile,
					suspectedTeInputFile,
					referenceProteinLengthDistributionFile,
					noDomainCDSMaskedCutoff,
					suspectedDomainCDSMaskedCutoff,
					proteinLengthBinning,
					workingDir,
					interproCommand,
					buscoCommand
					);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static final Path TE_RESOURCE_LOCATION = Path.of("abaqs/transposable-elements-pfams.txt");
	private static final Path SUSPECTED_TE_RESOURCE_LOCATION = Path.of("abaqs/suspected-transposable-elements-pfams.txt");

	private void processInput(
			Logger logger, 
			Path inputGff,
			Path outputResults,
			Path outputGff, 
			boolean verbose, 
			Path verboseOutputFolder,
			Path inputScaffoldsFasta, 
			Path inputProteinsFasta, 
			Path outputProteinsFasta, 
			Path inputDomains, 
			Gff3RecordIdMapper 
			gff3ProteinIdMapper, 
			FastaRecordIdMapper proteinFastaProteinIdMapper, 
			Pattern domainsProteinMapper, 
			int fastaWidth, 
			int geneCode,
			Path geneCodeFile,
			double isoformsMinimumOverlap, 
			String buscoDataString, 
			Path buscoDataFile, 
			MaskerFunction maskerFunction, 
			Path transposableElementsFile, 
			Path suspectedTransposableElementsFile, 
			Path referenceProteinLengthDistributionFile, 
			double noDomainCDSMaskedCutoff, 
			double suspectedDomainCDSMaskedCutoff,
			int proteinLengthBinningSize,
			Path workingDir,
			String interproCommand,
			String buscoCommand
			) throws IOException, InterruptedException {
		LoggerHelper.log(logger, Level.INFO, "Starting ABAQS version '%s'",VERSION);
		Instant started = Instant.now();
		
		if (verbose) {
			showJava(logger);
		}

		GeneCode ncbiGeneCode = loadGeneCode(logger,geneCode, geneCodeFile);
		GFF3Data gffData = null;
		GffParserSupport gffInputParserSupport = GffParserSupport.inferParserFromFileName(inputGff);
		switch (gffInputParserSupport) {
		case gff:
			LoggerHelper.log(logger, Level.INFO, "Loading input GFF3 from:'%s'",inputGff);
			break;
		case gtf:
			LoggerHelper.log(logger, Level.INFO, "Loading input GTF from:'%s'",inputGff);
		}
		try (BufferedReader inputReader = FilesHelper.newBufferedReaderOptionallyGzipped(inputGff)) {
			gffData = GFF3Data.parse(logger, inputReader, false, gffInputParserSupport);
		}
		LoggerHelper.log(logger, Level.INFO, "Data loaded, total %,d records (%,d top-level records)",gffData.records.size(),gffData.records.stream().filter(Gff3Record::filterForTopLevelRegularRecords).count());
		LoggerHelper.log(logger, Level.INFO, "Top records counts by type");
		CollectionsHelper.groupBy(gffData.records.stream().filter(Gff3Record::filterForTopLevelRegularRecords).collect(Collectors.toList()),r->r.type).entrySet().stream().sorted((e1,e2)->Integer.compare(e2.getValue().size(), e1.getValue().size())).forEach(entry->{
			LoggerHelper.log(logger, Level.INFO, "%s:\t%,d", gffInputParserSupport.fromType(entry.getKey()),entry.getValue().size());
		});
		LoggerHelper.log(logger, Level.INFO, "All records counts by type");
		CollectionsHelper.groupBy(gffData.getRecordsByPredicate(Gff3Record::filterForRegularRecords),r->r.type).entrySet().stream().sorted((e1,e2)->Integer.compare(e2.getValue().size(), e1.getValue().size())).forEach(entry->{
			LoggerHelper.log(logger, Level.INFO, "%s:\t%,d", gffInputParserSupport.fromType(entry.getKey()),entry.getValue().size());
		});
		if (inputScaffoldsFasta!=null) {
			Map<String, SimpleFastaSequenceWithId> scaffolds = loadScaffoldsFasta(logger, inputScaffoldsFasta);
			gffData = gffData.replaceScaffolds(scaffolds);
		} else if (!gffData.hasScaffolds()) {
			throw ErrorExitException.ofMessage("You need to provide ether path to scaffolds fasta or GFF file with #FASTA record");
		}
		validateScaffoldsFastaWithGffData(logger, gffData, gffData.scaffolds, verbose);

		Map<String, SimpleFastaSequenceWithIdAndExtra> proteins;
		if (inputProteinsFasta!=null) { // have proteins to load
			proteins = loadProteinsFastaWithIdMapper(logger, inputProteinsFasta, proteinFastaProteinIdMapper);
		} else { // will translate proteins
			proteins = translateProteinsFastaWithIdMapper(logger, gffData, gff3ProteinIdMapper, gffInputParserSupport.geneCodingPredicate(), ncbiGeneCode, verbose);
		}
		LoggerHelper.log(logger, Level.INFO, "Total %,d proteins", proteins.size());
		if (outputProteinsFasta!=null) {
			LoggerHelper.log(logger, Level.INFO, "Writing proteins fasta to '%s'", outputProteinsFasta);
			dumpFasta(logger,proteins, outputProteinsFasta, fastaWidth, StopCodonsRemove.none);
			LoggerHelper.log(logger, Level.INFO, "Wrote total %,d protein sequences", proteins.size());
		}
		final Map<String, Set<PfamDomain>> domains = loadOrComputePfamDomains(logger, inputDomains, domainsProteinMapper, verbose, proteins, workingDir, interproCommand, fastaWidth);
		
		final Set<PfamDomain> transposableElements = loadTEDomains(logger, "transposable elements", transposableElementsFile, TE_RESOURCE_LOCATION);
		final Set<PfamDomain> suspectedTransposableElements = loadTEDomains(logger, "suspected transposable elements", suspectedTransposableElementsFile, SUSPECTED_TE_RESOURCE_LOCATION);
		BuscoData buscoData = computeOrLoadBuscoData(logger, buscoDataString, buscoDataFile, proteins, workingDir, buscoCommand, fastaWidth);
		Map<Integer,Double> referenceProteinLengthDitribution = loadReferenceProteinLengthDistribution(logger,referenceProteinLengthDistributionFile);

		final Map<String /* mRNA.id */,GeneRecord> geneRecords = createGeneRecords(logger, gffData, maskerFunction, proteins, domains, gff3ProteinIdMapper, gffInputParserSupport.geneCodingPredicate(), transposableElements, suspectedTransposableElements, noDomainCDSMaskedCutoff, suspectedDomainCDSMaskedCutoff, verbose);
		if (verbose) {
			LoggerHelper.log(logger, Level.INFO, "Total collected %,d mRNA records for analisys",geneRecords.size());
		}

		LoggerHelper.log(logger, Level.INFO, "***** First pass (before filtering) *****");

		final Set<String> uniqueProteinsWithDomains = new HashSet<>();
		final Set<PfamDomain> uniqueDomains = new HashSet<>();
		geneRecords.forEach((id,rec)->{
			if (!CollectionsHelper.isNullOrEmpty(rec.domains)) {
				uniqueProteinsWithDomains.add(id);
				rec.domains.forEach(uniqueDomains::add);
			}
		});

		ABAQSData scoreBeforeFiltering = doComputation(logger, outputResults, gffData, geneRecords, domains, transposableElements, suspectedTransposableElements, referenceProteinLengthDitribution, buscoData, isoformsMinimumOverlap, proteinLengthBinningSize, verbose, verboseOutputFolder);

		Set<String> mRnaIdToRemove = new HashSet<>();
		geneRecords.forEach((id,rec)->{
			if (rec.detectedTtransposableElement) {
				mRnaIdToRemove.add(id);
				if (verbose) {
					LoggerHelper.log(logger, Level.INFO, "mRNA id:'%s' has detected TE, will be removed",id);
				}
			}
		});
		scoreBeforeFiltering.isoforms.values().forEach(set->set.forEach(rec->{				
			if (verbose) {
				LoggerHelper.log(logger, Level.INFO, "mRNA id:'%s' is isoform, will be removed",rec.mRNA.id);
			}
			mRnaIdToRemove.add(rec.mRNA.id);

		}));
		if (verbose) {
			LoggerHelper.log(logger, Level.INFO, "Total get %,d mRNA records for removal",mRnaIdToRemove.size());
		}

		GFF3Data filteredGff = gffData.cloneWithRecordPredicate(rec->{
			if (rec.catergory.equals(Gff3RecordCategory.regular)) {
				switch (rec.type) {
				case gene: return Gff3RecordFilteringResult.acceptedIfNotEmpty;
				case mRNA: 
					if (mRnaIdToRemove.contains(rec.id)) {
						return Gff3RecordFilteringResult.rejected;
					} else {
						return Gff3RecordFilteringResult.acceptedIfNotEmpty;
					}
				default: return Gff3RecordFilteringResult.accepted;
				}
			} else {
				return Gff3RecordFilteringResult.accepted;
			}
		});

		final Map<String /* mRNA.id */,GeneRecord> filteredGeneRecords = createGeneRecords(logger, filteredGff, maskerFunction, proteins, domains, gff3ProteinIdMapper, gffInputParserSupport.geneCodingPredicate(), transposableElements, suspectedTransposableElements, noDomainCDSMaskedCutoff, suspectedDomainCDSMaskedCutoff, verbose);
		if (verbose) {
			LoggerHelper.log(logger, Level.INFO, "Total collected %,d mRNA records for analisys after filtering",geneRecords.size());
		}

		LoggerHelper.log(logger, Level.INFO, "***** Second pass (after filtering) *****");

		final Set<String> uniqueProteinsWithDomainsAfterFiltering = new HashSet<>();
		final Set<PfamDomain> uniqueDomainsAfterFiltering = new HashSet<>();
		filteredGeneRecords.forEach((id,rec)->{
			if (!CollectionsHelper.isNullOrEmpty(rec.domains)) {
				uniqueProteinsWithDomainsAfterFiltering.add(id);
				rec.domains.forEach(uniqueDomainsAfterFiltering::add);
			}
		});

		ABAQSData scoreAfterFiltering = doComputation(logger, outputResults, filteredGff, filteredGeneRecords, domains, transposableElements, suspectedTransposableElements, referenceProteinLengthDitribution, buscoData, isoformsMinimumOverlap, proteinLengthBinningSize, verbose, verboseOutputFolder);

		if (outputGff!=null) {
			GffParserSupport gffOutputParserSupport = GffParserSupport.inferParserFromFileName(outputGff);
			switch (gffOutputParserSupport) {
			case gff:
				LoggerHelper.log(logger, Level.INFO, "Saving after filtering GFF3 records to:'%s'",outputGff);
				break;
			case gtf:
				LoggerHelper.log(logger, Level.INFO, "Saving after filtering GTF records to:'%s'",outputGff);
			}
			try (PrintWriter outputGff3Writer = new PrintWriter(FilesHelper.newOutputStreamOptionallyGzipped(outputGff)) ) {
				// TODO: copy structure excluding TE and isoforms (except the biggest length) and print it. Note that regular genes records that have no mrna children must be deleted
				filteredGff.printAll(outputGff3Writer, fastaWidth, gffOutputParserSupport);
			}
		}

		if (verbose) {
			LoggerHelper.log(logger, Level.INFO, "ABAQS score for '%s' before filtering:%.4f",inputGff,scoreBeforeFiltering.abaqsScore);
		}
		try (PrintWriter resultsOutputWriter = FilesHelper.newPrintWriterOrStdOutput(outputResults)) {
			resultsOutputWriter.format("ABAQS from input:\t'%s'\nbefore filtering\n\n",inputGff);

			resultsOutputWriter.format("Total records:\t%d\n",gffData.records.size());
			resultsOutputWriter.format("Total genes:\t%d\n",gffData.records.stream().filter(Gff3Record::filterForTopLevelRegularRecords).count());
			resultsOutputWriter.format("Total scaffolds:\t%d\n",gffData.scaffolds.size());
			resultsOutputWriter.format("Total proteins:\t%d\n",geneRecords.size());
			resultsOutputWriter.format("Total proteins with domains:\t%d\n",uniqueProteinsWithDomains.size());
			resultsOutputWriter.format("Total unique domains:\t%d\n",uniqueDomains.size());
			resultsOutputWriter.format("Protein lengths distribution factor:\t%.4f\n",scoreBeforeFiltering.proteinLengthsDistributionFactor);
			resultsOutputWriter.format("Incomplete genes factor:\t%.4f\n",scoreBeforeFiltering.incompleteGenesFactor);
			resultsOutputWriter.format("Transposable elements factor:\t%.4f\n",scoreBeforeFiltering.transposableElementsFactor);
			resultsOutputWriter.format("Isoforms count:\t%,d\n",scoreBeforeFiltering.isoforms.size());
			resultsOutputWriter.format("Isoforms factor:\t%.4f\n",scoreBeforeFiltering.isoformsFactor);
			resultsOutputWriter.format("BUSCO duplicated factor:\t%.4f\n",scoreBeforeFiltering.buscoDuplicatedFactor);
			resultsOutputWriter.format("BUSCO complete factor:\t%.4f\n",scoreBeforeFiltering.buscoCompleteFactor);
			resultsOutputWriter.format("ABAQS score:\t%.4f\n\n",scoreBeforeFiltering.abaqsScore);

			resultsOutputWriter.format("ABAQS after filtering\n\n",filteredGff);
			resultsOutputWriter.format("Total records:\t%d\n",filteredGff.records.size());
			resultsOutputWriter.format("Total genes:\t%d\n",filteredGff.records.stream().filter(Gff3Record::filterForTopLevelRegularRecords).count());
			resultsOutputWriter.format("Total scaffolds:\t%d\n",filteredGff.scaffolds.size());
			resultsOutputWriter.format("Total proteins:\t%d\n",filteredGeneRecords.size());
			resultsOutputWriter.format("Total proteins with domains:\t%d\n",uniqueProteinsWithDomainsAfterFiltering.size());
			resultsOutputWriter.format("Total unique domains:\t%d\n",uniqueDomainsAfterFiltering.size());
			resultsOutputWriter.format("Protein lengths distribution factor:\t%.4f\n",scoreAfterFiltering.proteinLengthsDistributionFactor);
			resultsOutputWriter.format("Incomplete genes factor:\t%.4f\n",scoreAfterFiltering.incompleteGenesFactor);
			resultsOutputWriter.format("Transposable elements factor:\t%.4f\n",scoreAfterFiltering.transposableElementsFactor);
			resultsOutputWriter.format("Isoforms count:\t%,d\n",scoreAfterFiltering.isoforms.size());
			resultsOutputWriter.format("Isoforms factor:\t%.4f\n",scoreAfterFiltering.isoformsFactor);
			resultsOutputWriter.format("BUSCO duplicated factor:\t%.4f\n",scoreAfterFiltering.buscoDuplicatedFactor);
			resultsOutputWriter.format("BUSCO complete factor:\t%.4f\n",scoreAfterFiltering.buscoCompleteFactor);
			resultsOutputWriter.format("ABAQS score:\t%.4f\n",scoreAfterFiltering.abaqsScore);
		}

		LoggerHelper.log(logger, Level.INFO, "All done, time:%s",Duration.between(started, Instant.now()));
	}


	private void validateScaffoldsFastaWithGffData(Logger logger, GFF3Data gffData, Map<String, SimpleFastaSequenceWithId> scaffolds, boolean verbose) {
		MutableBoolean hasErrors = new MutableBoolean(false);
		gffData.records.forEach(rec->{
			if (Gff3RecordCategory.regular.equals(rec.catergory)) {
				if (rec.seqid!=null && !scaffolds.containsKey(rec.seqid)) {
					LoggerHelper.log(logger, Level.SEVERE, "Scaffold '%s' referenced from gff record [%s] is missing in scaffold fasta file",rec.seqid, rec.id);
					hasErrors.setTrue();
				}
			}
		});
		if (hasErrors.booleanValue()) {
			throw new RuntimeException("Failed validation scaffolds fasta against gff records");
		}
	}

	private static final Gff3RecordFilter getFilterBymRnaIdsToExclude(final Set<String> mRnaIdsToExclude) {
		return rec->{
			if (rec.catergory.equals(Gff3RecordCategory.regular)) {
				switch (rec.type) {
				case gene: return Gff3RecordFilteringResult.acceptedIfNotEmpty;
				case mRNA: 
					if (mRnaIdsToExclude.contains(rec.id)) {
						return Gff3RecordFilteringResult.rejected;
					} else {
						return Gff3RecordFilteringResult.acceptedIfNotEmpty;
					}
				default: return Gff3RecordFilteringResult.accepted;
				}
			} else {
				return Gff3RecordFilteringResult.accepted;
			}
		};
	};


	private ABAQSData doComputation(Logger logger, 
			Path outputResults, 
			GFF3Data gffData,
			Map<String /* mRNA.id */,GeneRecord> geneRecords,
			Map<String, Set<PfamDomain>> domains,
			Set<PfamDomain> transposableElements,
			Set<PfamDomain> suspectedTransposableElements,
			Map<Integer,Double> referenceProteinLengthDitribution,
			BuscoData buscoData,
			double isoformsMinimumOverlap,
			int proteinLengthBinningSize,
			boolean verbose,
			Path verboseOutputFolder
			) throws IOException {

		Map<GeneRecord, Set<GeneRecord>> isoforms = detectIsoforms(logger, gffData, geneRecords, isoformsMinimumOverlap, verbose); 
		if (verbose) {
			isoforms.entrySet().stream().sorted((e1,e2)->StandardComparatorsHelper.stringAndNumbersCompareIgnoreCase(e1.getKey().mRNA.id, e2.getKey().mRNA.id).toComparatorResult()).forEach(entry->{
				GeneRecord id = entry.getKey();
				Set<GeneRecord> recs = entry.getValue();
				String tailIds = recs.stream().sorted(GeneRecord::sortByProteinLengthDesc).map(r->String.format("[%s]",r.mRNA.id)).collect(Collectors.joining(":"));
				String tailDetails = recs.stream().sorted(GeneRecord::sortByProteinLengthDesc).map(r->String.format("(%d-%d/%d aa)",r.mRNA.start,r.mRNA.end, r.protein.sequence.length())).collect(Collectors.joining(":"));
				LoggerHelper.log(logger, Level.INFO, "Isoform: [%s]:%s %s/(%d-%d/%d aa):%s (%s)",id.mRNA.id,tailIds,id.mRNA.seqid,id.mRNA.start,id.mRNA.end, id.protein.sequence.length(), tailDetails, id.mRNA.strand);
			});
		}
		MutableInt totalGenesInIsoforms = new MutableInt();
		isoforms.forEach((id,recs)->totalGenesInIsoforms.add(recs.size()));
		LoggerHelper.log(logger, Level.INFO, "Found total %,d isoform groups having total %,d + %,d = %,d genes",isoforms.size(),isoforms.size(),totalGenesInIsoforms.intValue(),isoforms.size()+totalGenesInIsoforms.intValue());

		double isoformsFactor = (double) isoforms.size() / (double)geneRecords.size();
		double buscoCompleteFactor = Double.NaN;
		double buscoDuplicatedFactor = Double.NaN;
		if (buscoData!=null) {
			buscoCompleteFactor = buscoData.complete;
			buscoDuplicatedFactor = buscoData.duplicated/(1.0+buscoData.duplicated);
		} else {
			buscoCompleteFactor = 1.0;
			buscoDuplicatedFactor = 0.0;
		}
		double incompleteGenesFactor = computeIncompleteGenesFactor(logger,geneRecords,verbose);
		double transposableElementsFactor = computeTransposableElementsFactor(logger,geneRecords,transposableElements,suspectedTransposableElements,verbose);
		Map<Integer,Double> organismProteinLengthDitribution = loadOrganismProteinLengthDistribution(logger,geneRecords.values().stream().filter(r->!r.detectedTtransposableElement).map(r->r.protein).collect(Collectors.toList()),proteinLengthBinningSize,verbose,verboseOutputFolder);
		double proteinLengthsDistributionFactor = computeProteinLengthDistributionFactor(logger, organismProteinLengthDitribution, referenceProteinLengthDitribution,verbose,verboseOutputFolder);
		return new ABAQSData(isoformsFactor, buscoCompleteFactor, buscoDuplicatedFactor, incompleteGenesFactor, transposableElementsFactor, proteinLengthsDistributionFactor, isoforms);
	}

	private static final Path GENE_CODE_LOCATION = Path.of("ncbi/gc.prt");
	private GeneCode loadGeneCode(Logger logger, int geneCode, Path geneCodeFile) throws SocketException, IOException {
		if (geneCodeFile!=null) {
			try (InputStream in = FilesHelper.newInputStreamOptionallyGzipped(geneCodeFile)) {
				return GeneCodeHelper.loadAndParseGeneCodes(logger, in).get(geneCode);
			}
		} else {
			try (InputStream in = IoHelper.openResourceStream(GENE_CODE_LOCATION)) {
				return GeneCodeHelper.loadAndParseGeneCodes(logger, in).get(geneCode);
			}
		}
	}

	private static final double limits(double d, double min, double max) {
		if (d<min) {
			return min;
		} else if (d>max) {
			return max;
		} else {
			return d;
		}
	}

	private static final class DistributionComparisonPair {
		private double organismValue=0.0;
		private double referenceValue=0.0;
	}

	private static final Path COMPUTATIONS_VERBOSE_FILE = Path.of("computations.tsv");
	private double computeProteinLengthDistributionFactor(Logger logger, Map<Integer, Double> organismProteinLengthDitribution, Map<Integer, Double> referenceProteinLengthDitribution, boolean verbose, Path verboseOutputFolder) throws IOException {
		final Map<Integer,DistributionComparisonPair> comparisonPairs = new HashMap<>();
		organismProteinLengthDitribution.forEach((length,value)->comparisonPairs.computeIfAbsent(length, k->new DistributionComparisonPair()).organismValue=value);
		referenceProteinLengthDitribution.forEach((length,value)->comparisonPairs.computeIfAbsent(length, k->new DistributionComparisonPair()).referenceValue=value);
		final MutableDouble sumDiff = new MutableDouble();
		final MutableDouble sumBase = new MutableDouble();
		if (verbose || verboseOutputFolder!=null) {
			Path verboseOutput = verboseOutputFolder!=null?verboseOutputFolder.resolve(COMPUTATIONS_VERBOSE_FILE):null;
			try (PrintWriter out = new PrintWriter(FilesHelper.newPrintWriterOrStdOutput(verboseOutput))) {
				out.format("%s\t%s\t%s\t%s\t%s\n", "length","referenceValue","organismValue","diff","base");
				comparisonPairs.forEach((length,pair)->{
					if (length>0) { // Ignore zero length
						double diff = (((double)length) + 0.5) * (pair.referenceValue - pair.organismValue);
						double base = (((double)length) + 0.5) * pair.referenceValue;
						sumDiff.add(diff);
						sumBase.add(base);
						out.format("%d\t%.12f\t%.12f\t%.12f\t%.12f\n", length,pair.referenceValue,pair.organismValue,diff,base);
					}
				});
				out.format("\n\nTotal diff:\t%.12f\n", sumDiff.doubleValue());
				out.format("Total base:\t%.12f\n", sumBase.doubleValue());
				out.format("Raw PLD factor:\t%.12f\n", 1.0 - sumDiff.doubleValue() / sumBase.doubleValue());
			};
		} else {
			comparisonPairs.forEach((length,pair)->{
				if (length>0) { // Ignore zero length
					double diff = (((double)length) + 0.5) * (pair.referenceValue - pair.organismValue);
					double base = (((double)length) + 0.5) * pair.referenceValue;
					sumDiff.add(diff);
					sumBase.add(base);
				}
			});
		}

		return limits(1.0 - sumDiff.doubleValue() / sumBase.doubleValue(),0.0,1.0);
	}

	private static final Path BINS_VERBOSE_FILE = Path.of("bins.tsv");
	private Map<Integer, Double> loadOrganismProteinLengthDistribution(Logger logger, Collection<SimpleFastaSequenceWithIdAndExtra> proteins, int binSize, boolean verbose, Path verboseOutputFolder) throws IOException {
		BinnedCollection<SimpleFastaSequenceWithIdAndExtra> binnedRecords[] = CollectionsHelper.binCollectionWithFixedBinSize(proteins, r->r.sequence.length(), binSize, 0.0, Double.NaN);
		final double totalCount = (double) proteins.size();
		Map<Integer,Double> ret = new HashMap<>(binnedRecords.length);
		if (verbose || verboseOutputFolder!=null) {
			if (verboseOutputFolder!=null) {
				FilesHelper.createFolder(verboseOutputFolder);
			}
			Path verboseOutput = verboseOutputFolder!=null?verboseOutputFolder.resolve(BINS_VERBOSE_FILE):null;
			try (PrintWriter out = new PrintWriter(FilesHelper.newPrintWriterOrStdOutput(verboseOutput))) {
				out.format("%s\t%s\t%s\t%s\t%s\t%s\n", "bin","start","end","count","nosmalized count","list");
				for (int index=0;index<binnedRecords.length;index++) {
					double normilizedValue = ((double)binnedRecords[index].entries.size())/totalCount; 
					ret.put(index, normilizedValue);
					out.format("%d\t%f\t%f\t%d\t%.12f\t%s\n", index,binnedRecords[index].fromBinValue,binnedRecords[index].toBinValue,binnedRecords[index].entries.size(),normilizedValue,binnedRecords[index].entries.stream().map(s->String.format("%s:%d", s.id, s.sequence.length())).collect(Collectors.joining(",")));
				}
			}
		} else {
			for (int index=0;index<binnedRecords.length;index++) {
				double normilizedValue = ((double)binnedRecords[index].entries.size())/totalCount; 
				ret.put(index, normilizedValue);
			}
		}
		LoggerHelper.log(logger, Level.INFO, "Binned %,d proteins to %,d bins",proteins.size(),ret.size());
		return ret;
	}

	private static final Pattern PROTEIN_LENGTH_RECORD = Pattern.compile("(\\d+)\\W+([\\d\\.\\-+e]+)", Pattern.CASE_INSENSITIVE);
	private static final Path REFERENCE_PROTEIN_LENGTH_RESOURCE = Path.of("abaqs/reference-proteins-length-distribution.tsv.gz");
	private Map<Integer, Double> loadReferenceProteinLengthDistribution(Logger logger, Path referenceProteinLengthDistributionFile) throws IOException {
		final Map<Integer,Double> distribution = new HashMap<>();
		try (BufferedReader reader=new BufferedReader(new InputStreamReader(openFileOrStream(logger, "reference protein lengths", referenceProteinLengthDistributionFile, REFERENCE_PROTEIN_LENGTH_RESOURCE)))) {
			reader.lines().forEach(line->{
				Matcher matcher = PROTEIN_LENGTH_RECORD.matcher(line);
				if (matcher.matches()) {
					Integer length = Integer.valueOf(matcher.group(1));
					Double value = Double.valueOf(matcher.group(2));
					distribution.put(length,value);
				}
			});
		}
		final MutableDouble totalSum = new MutableDouble();
		// Normalize distribution to total sum = 1.0
		distribution.forEach((length,value)->totalSum.add(value));
		final Map<Integer,Double> ret = new HashMap<>(distribution);
		distribution.forEach((length,value)->ret.put(length, value/totalSum.doubleValue()));
		LoggerHelper.log(logger, Level.INFO, "Loaded total %,d record of the reference distribution",ret.size());
		return ret;

	}

	private double computeTransposableElementsFactor(Logger logger, Map<String, GeneRecord> geneRecords, Set<PfamDomain> transposableElements, Set<PfamDomain> suspectedTransposableElements, boolean verbose) {
		final MutableInt teCount = new MutableInt();
		geneRecords.forEach((id,record)->{
			if (record.detectedTtransposableElement) {
				teCount.increment();
				if (verbose) LoggerHelper.log(logger, Level.INFO, "Found TE: [%s]:%s",record.mRNA.id, record.domains!=null?record.domains.stream().map(d->d.id).collect(Collectors.joining(",")):"no domains");
			}
		});
		LoggerHelper.log(logger, Level.INFO, "Found %,d TE or suspected TE",teCount.intValue());
		return teCount.doubleValue() / (double) geneRecords.size();
	}

	/*
	Calculate the proportion of TE t by (# of TE gene models/total # of gene models)
	TEs are identified from the Interpro data file as
	a. Has any domain from the known TE list, regardless of other domain content.
	b. Any model without domains that has CDS masking > 20%. The location of masking is obtained from the softmasked assembly file.
	c. If suspicious domain alone, consider as TE if CDS masking > 90%
	 */
	private boolean isTransposableElement(Gff3Record mRNA, Set<PfamDomain> domains, double portionOfCDSMasked, Set<PfamDomain> transposableElements, Set<PfamDomain> suspectedTransposableElements, double noDomainCDSMaskedCutoff, double suspectedDomainCDSMaskedCutoff, boolean verbose) {
		// a. Has any domain from the known TE list, regardless of other domain content.
		// b. Any model without domains that has CDS masking > 20%. The location of masking is obtained from the softmasked assembly file.
		//		if (CollectionsHelper.isNullOrEmpty(domains) && (Double.isNaN(noDomainCDSMaskedCutoff) || portionOfCDSMasked>noDomainCDSMaskedCutoff)) {
		//			return true;
		//		};
		// c. If suspicious domain alone, consider as TE if CDS masking > 90%
		MutableBoolean hasTe = new MutableBoolean(false);
		MutableBoolean hasNoDomainTe = new MutableBoolean(false);
		MutableBoolean hasSuspectedTe = new MutableBoolean(false);
		MutableBoolean hasOtherDomains = new MutableBoolean(false);
		
		if (CollectionsHelper.isNullOrEmpty(domains)) {
			if (Double.isNaN(noDomainCDSMaskedCutoff) || portionOfCDSMasked>noDomainCDSMaskedCutoff) {
				hasNoDomainTe.setTrue();
				if (verbose) LoggerHelper.log(logger, Level.INFO, "Detected no domains transposable element in record [%s], portion of CDS masked:%.3f%%", mRNA.id, portionOfCDSMasked*100.0);
			}
		} else {
			domains.stream().forEach(dom->{
				if (transposableElements.contains(dom)) {
					hasTe.setTrue();
					if (verbose) LoggerHelper.log(logger, Level.INFO, "Detected transposable element '%s' in record [%s]", dom.id, mRNA.id);
				}
				if (suspectedTransposableElements.contains(dom) && (Double.isNaN(suspectedDomainCDSMaskedCutoff) || portionOfCDSMasked>suspectedDomainCDSMaskedCutoff)) {
					hasSuspectedTe.setTrue();
					if (verbose) LoggerHelper.log(logger, Level.INFO, "Detected suspected transposable element '%s' in record [%s], portion of CDS masked:%.3f%%", dom.id, mRNA.id, portionOfCDSMasked*100);
				}
				if (!suspectedTransposableElements.contains(dom)) {
					hasOtherDomains.setTrue();
				}
			});
		}
		return hasTe.booleanValue() || hasNoDomainTe.booleanValue() || (!hasOtherDomains.booleanValue() && hasSuspectedTe.booleanValue());
	}

	private static final Pattern PFAM_PATTERN = Pattern.compile("pf\\d+", Pattern.CASE_INSENSITIVE|Pattern.MULTILINE);
	private Set<PfamDomain> loadTEDomains(Logger logger, String prefix, Path elementsFile, Path resourceLocation) throws IOException {
		Set<PfamDomain> ret = new HashSet<>();
		try (BufferedReader reader=new BufferedReader(new InputStreamReader(openFileOrStream(logger, prefix, elementsFile, resourceLocation)))) {
			reader.lines().forEach(line->{
				if (!PatternHelper.COMMENT_LINE.matcher(line).matches()) {
					Matcher matcher = PFAM_PATTERN.matcher(line);
					while (matcher.find()) {
						ret.add(PfamDomain.of(matcher.group(0).toLowerCase()));
					}
				}
			});
		}
		LoggerHelper.log(logger, Level.INFO, "Loaded total %,d of %s",ret.size(),prefix);
		return ret;
	}

	private InputStream openFileOrStream(Logger logger, String prefix, Path file, Path resource) throws IOException {
		if (file!=null) {
			LoggerHelper.log(logger, Level.INFO, "Using %s file: '%s'",prefix,file);
			return FilesHelper.newInputStreamOptionallyGzipped(file);
		} else {
			LoggerHelper.log(logger, Level.INFO, "Using internal %s",prefix);
			if (FilesHelper.isGzip(resource)) {
				return new GZIPInputStream(IoHelper.openResourceStream(resource));
			} else {
				return IoHelper.openResourceStream(resource);
			}
		}
	}

	private double computeIncompleteGenesFactor(Logger logger, Map<String, GeneRecord> geneRecords, boolean verbose) {
		final MutableInt incompleteGenesCount = new MutableInt();

		geneRecords.forEach((id,record)->{
			if (record.protein!=null && record.protein.sequence.length()>0) {
				if (isIncomplete(record)) {
					incompleteGenesCount.increment();
					if (verbose) LoggerHelper.log(logger, Level.INFO, "Incomplete gene: [%s]:'%s'", record.mRNA.id,record.protein.sequence);
				}
			}
		});
		LoggerHelper.log(logger, Level.INFO, "Found %,d incomplete genes",incompleteGenesCount.intValue());
		return 1.0 - incompleteGenesCount.doubleValue() / (double) geneRecords.size();
	}

	private boolean isIncomplete(GeneRecord record) {
		if (record!=null) {
			if (record.protein!=null && record.protein.sequence!=null) {
				char[] protein = record.protein.sequence.toUpperCase().toCharArray();
				if (protein[0]=='M' || record.mRNA.children.stream().anyMatch(c->Gff3Type.start_codon.equals(c.type))) { // has start codon
					if (protein[protein.length-1]=='*' || record.mRNA.children.stream().anyMatch(c->Gff3Type.stop_codon.equals(c.type))) { // has stop codon
						for (int index=1;index<protein.length-1;index++) {
							if (protein[0]=='*') {
								return true; // inner stop codon
							}
						}
						return false; // is complete
					} else {
						return true; // no stop codon
					}
				} else {
					return true; // no start codon
				}
			} else {
				return true; // empty is incomplete
			}
		} else {
			throw new NullPointerException("Gene record is null");
		}
	}
	
	//  short_summary.specific.hypocreaceae_odb12.busco_output_2.txt
	private static final Pattern BUSCO_OUTPUT_FILTER = Pattern.compile("short_summary\\.specific\\..+\\.txt", Pattern.CASE_INSENSITIVE);
	
	private BuscoData computeOrLoadBuscoData(Logger logger, String buscoDataString, Path buscoDataFile, Map<String, SimpleFastaSequenceWithIdAndExtra> proteins, Path workingDir, String buscoCommand, int fastaWidth) throws IOException, InterruptedException {
		if (!TextHelper.isNullOrEmpty(buscoDataString)) {
			LoggerHelper.log(logger, Level.INFO, "Using provided BUSCO summary:'%s'",buscoDataString);
			return BuscoData.of(buscoDataString);
		} else if (buscoDataFile!=null) {
			LoggerHelper.log(logger, Level.INFO, "Loading BUSCO from file:'%s'",buscoDataFile);
			return BuscoData.ofFile(buscoDataFile);
		} else if (!TextHelper.isNullOrEmpty(buscoCommand)) {
			Path buscoWorkingDir = workingDir.resolve("busco");
			String translatedBuscoCommand = substituteWorkingDir(buscoCommand,buscoWorkingDir.toString());
			// docker run --rm --user $(id -u):$(id -g) --volume $(pwd):/busco_wd --workdir /busco_wd ezlabgva/busco:v6.1.0_cv3 busco --auto-lineage-euk --cpu 12 --mode prot --in Clamy1_translated-proteins.fasta --out busco_output --force
			List<String> command = new ArrayList<>();
			TextHelper.splitAndParceToCollection(command, translatedBuscoCommand, PatternHelper.SPACE_LINE, s->s);
			FilesHelper.createFolder(buscoWorkingDir);
			Path buscoProteinFasta = buscoWorkingDir.resolve("busco-proteins.fasta");
			dumpFasta(logger, proteins, buscoProteinFasta, fastaWidth, StopCodonsRemove.none);
			Path buscoOutput = buscoWorkingDir.resolve("busco-output").toAbsolutePath();
			CollectionsHelper.addAll(command, "--mode", "prot", "--in", buscoProteinFasta.toAbsolutePath().toString(), "--out_path", buscoWorkingDir.toString(),  "--out", buscoOutput.getFileName().toString(), "--force");
			LoggerHelper.log(logger, Level.INFO, "Computing BUSCO using command line '%s' in directory: '%s'", command.stream().collect(Collectors.joining(" ")), buscoWorkingDir);
			ProcessBuilder builder = new ProcessBuilder(command);
			Process run = builder
			.directory(buscoWorkingDir.toFile())
			.redirectError(ProcessBuilder.Redirect.INHERIT)
			.redirectOutput(ProcessBuilder.Redirect.INHERIT)
			.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")))
			.start();
			int output = run.waitFor();
			if (output!=0) {
				throw ErrorExitException.ofMessage("BUSCO analisys failed, rc=%d", output);
			}
			List<Path> accepted = FilesHelper.loadDirectory(buscoOutput, new PathFilter() {
				
				@Override
				public boolean accept(Path path, BasicFileAttributes attrs) throws IOException {
					return Files.isRegularFile(path) && BUSCO_OUTPUT_FILTER.matcher(path.getFileName().toString()).matches();
				}
			} );
			LoggerHelper.log(logger, Level.INFO, "Computing BUSCO completed");
			if (accepted.size()>0) {
				Path buscoFile = accepted.get(0);
				LoggerHelper.log(logger, Level.INFO, "Found BUSCO output file: '%s'",buscoFile);
				return BuscoData.ofFile(buscoFile);
				
				
			} else {
				throw ErrorExitException.ofMessage("No BUSCO output file produced");
			}
		} else {
			LoggerHelper.log(logger, Level.INFO, "No BUSCO data present");
			return null;
		}
	}

	private static final Pattern WORKING_DIR_SUBST = Pattern.compile("\\$[\\[\\{]working-dir[\\]\\}]",Pattern.CASE_INSENSITIVE);
	private String substituteWorkingDir(String buscoCommand, String workingDir) {
		return WORKING_DIR_SUBST.matcher(buscoCommand).replaceAll(workingDir);
	}

	// by each member of isoforms set 
	private Map<GeneRecord /* longest protein */, Set<GeneRecord> /* excluding longestProtein */ > detectIsoforms(Logger logger, GFF3Data gff3Data, Map<String,GeneRecord> geneRecords, double isoformsMinimumOverlap, boolean verbose) {
		Map<String /* mRNA.id */, Set<GeneRecord>> collectedIsoforms = new HashMap<>();
		// Let do the direct GFF isoforms Detection
		final MutableInt gffIsoformsCount = new MutableInt();
		gff3Data.getRecordsByPredicate(r->Gff3Type.gene.equals(r.type)).forEach(gene->{
			List<Gff3Record> allRNAs = gene.getAllByPredicateInclusive(r->Gff3Type.mRNA.equals(r.type));
			if (allRNAs.size()>1) {
				gffIsoformsCount.increment();
				Set<GeneRecord> isoforms = new HashSet<>();
				allRNAs.forEach(mRna->isoforms.add(geneRecords.get(mRna.id)));
				isoforms.forEach(rec->{ // Adding all of them
					collectedIsoforms.computeIfAbsent(rec.mRNA.id, key->new HashSet<>()).add(rec);
				});
			}
		});
		if (verbose) {
			LoggerHelper.log(logger, Level.INFO, "Found %,d GFF3 isoforms",gffIsoformsCount.intValue());
		}
		GFF3Data currentData = gff3Data; 
		MutableBoolean detected = new MutableBoolean();
		final MutableInt overlappedCount = new MutableInt();
		do { 
			// loop until we can detect at least 1 mapped pair
			// filter all gff records to remove already found mrna that must be removed
			currentData = currentData.cloneWithRecordPredicate(getFilterBymRnaIdsToExclude(getAllIsoformsmRnaIdExcludingLongest(collectedIsoforms))); 
			detected.setFalse();
			FeatureTrack track = FeatureTrack.createTrackFromGff3Data(currentData, new TrackNameAndType(null, "gff3Data", FeatureTrackType.model), null, null);
			TrackToTrackMapping selfMapping;
			if (verbose) {
				selfMapping = FeatureTrack.mapTwoTracksByPositionOverlap(logger,track,track, (p1,p2)->FeaturePair.compareByOverlapDesc(p1,p2));
			} else {
				selfMapping = FeatureTrack.mapTwoTracksByPositionOverlap(null,track,track, (p1,p2)->FeaturePair.compareByOverlapDesc(p1,p2));
			}
			selfMapping.mappedPairs.forEach(pair->{
				if (pair.overlap>isoformsMinimumOverlap) {
					detected.setTrue();
					overlappedCount.increment();
					String mRNAIdA = pair.a.name;
					String mRNAIdB = pair.b.name;
					Set<GeneRecord> byKeyA = collectedIsoforms.get(mRNAIdA);
					Set<GeneRecord> byKeyB = collectedIsoforms.get(mRNAIdB);
					if (byKeyA==null && byKeyB==null) {
						// create new set and add both
						Set<GeneRecord> isoforms = new HashSet<>();
						isoforms.add(geneRecords.get(mRNAIdA));
						isoforms.add(geneRecords.get(mRNAIdB));
						isoforms.forEach(rec->{
							collectedIsoforms.computeIfAbsent(rec.mRNA.id, key->new HashSet<>()).add(rec);
						});
					} else  if (byKeyA!=null && byKeyB==null) {
						// add B
						byKeyA.add(geneRecords.get(mRNAIdB));
						collectedIsoforms.put(mRNAIdB, byKeyA);
					} else if (byKeyB!=null && byKeyA==null) {
						// add A
						byKeyB.add(geneRecords.get(mRNAIdA));
						collectedIsoforms.put(mRNAIdA, byKeyB);
					} else {
						// both are found - may need to merge isoforms sets
						if (!byKeyA.equals(byKeyB)) { // if equal - they are the same set, nothing to do
							// Remove all references in collected isoforms to set B
							collectedIsoforms.values().removeIf(value -> value == byKeyB);
							// Add all Records from set B to set A
							byKeyA.addAll(byKeyB);
							// Add references to set A by all keys from set B
							byKeyB.forEach(rec->{
								collectedIsoforms.put(rec.mRNA.id, byKeyA);
							});
						}
					}
				}
			});
		} while (detected.booleanValue());


		if (verbose) {
			LoggerHelper.log(logger, Level.INFO, "Found %,d gene pairs overlapped by > %.2f%%",overlappedCount.intValue(),isoformsMinimumOverlap*100.0);
		}
		Map<GeneRecord, Set<GeneRecord>> ret = new HashMap<>();
		collectedIsoforms.values().forEach(isoforms->{
			IsoformsSet set = selectIsoformsToRemove(isoforms);
			ret.put(set.longest, set.allBuLongest);
		});
		return ret;
	}

	private static final Set<String> getAllIsoformsmRnaIdExcludingLongest(Map<String, Set<GeneRecord>> collectedIsoforms) {
		Set<String> ret = new HashSet<>();
		collectedIsoforms.values().forEach(rawIsoforms->ret.addAll(selectIsoformsToRemove(rawIsoforms).allBuLongest.stream().map(r->r.mRNA.id).collect(Collectors.toList())));
		return ret;
	}


	private static final class IsoformsSet {
		private final GeneRecord longest;
		private final Set<GeneRecord> allBuLongest;
		private IsoformsSet(GeneRecord longest, Set<GeneRecord> allBuLongest) {
			this.longest = longest;
			this.allBuLongest = allBuLongest;
		}
	}
	// from the set of all isoforms return all but the longest protein
	private static final IsoformsSet selectIsoformsToRemove(Set<GeneRecord> isoforms) {
		Set<GeneRecord> allButLongest = new HashSet<>();
		Iterator<GeneRecord> it = isoforms.stream().sorted(GeneRecord::sortByProteinLengthDesc).iterator();
		GeneRecord longest = it.next(); // skip the longest
		while (it.hasNext()) {
			GeneRecord rec = it.next();
			allButLongest.add(rec);
		}
		return new IsoformsSet(longest, allButLongest);
	}


	private Map<String,GeneRecord> createGeneRecords(Logger logger, GFF3Data gffData, MaskerFunction maskerFunction,  Map<String, SimpleFastaSequenceWithIdAndExtra> effectiveProteins, Map<String, Set<PfamDomain>> domains, Gff3RecordIdMapper gff3ProteinIdMapper, Predicate<Gff3Record> geneCodingPredicate, Set<PfamDomain> transposableElements, Set<PfamDomain> suspectedTransposableElements, double noDomainCDSMaskedCutoff, double suspectedDomainCDSMaskedCutoff, boolean verbose) {
		Map<String,GeneRecord> ret = new HashMap<>();

		gffData.records.stream().filter(r->Gff3Type.gene.equals(r.type)).forEach(geneRecord->{
			List<Gff3Record> mRNAs = geneRecord.getAllByPredicateInclusive(geneCodingPredicate);
			mRNAs.stream().forEach(mRNA->{
				MutableInt cdsStart = new MutableInt(Integer.MAX_VALUE);
				MutableInt cdsEnd = new MutableInt(Integer.MIN_VALUE);
				geneRecord.getAllByPredicateInclusive(r->Gff3Type.CDS.equals(r.type)).forEach(cds->{
					if (cds.start<cdsStart.intValue()) {
						cdsStart.setValue(cds.start);
					}
					if (cds.end>cdsEnd.intValue()) {
						cdsEnd.setValue(cds.end);
					}
				});
				String proteinId = gff3ProteinIdMapper.apply(mRNA);
				double scaffoldCDSMasked = computeScaffoldMaskedFactor(gffData.scaffolds.get(mRNA.seqid),mRNA, maskerFunction);
				boolean detectedTtransposableElement = isTransposableElement(mRNA, domains.get(proteinId), scaffoldCDSMasked, transposableElements, suspectedTransposableElements, noDomainCDSMaskedCutoff, suspectedDomainCDSMaskedCutoff, verbose);
				GeneRecord record = new GeneRecord(mRNA, mRNAs.size(), cdsStart.intValue(), cdsEnd.intValue(), effectiveProteins.get(proteinId), domains.get(proteinId), scaffoldCDSMasked, detectedTtransposableElement);
				ret.put(mRNA.id,record);
			});
		});
		return ret;
	}

	private double computeScaffoldMaskedFactor(SimpleFastaSequenceWithId simpleFastaSequenceWithId, Gff3Record mRNA, MaskerFunction maskerFunction) {
		final MutableInt totalCount = new MutableInt();
		final MutableInt maskedCount = new MutableInt();
		mRNA.getAllByPredicateInclusive(r->Gff3Type.CDS.equals(r.type)).forEach(cds->{
			for (int pos=cds.start; pos<=cds.end; pos++) {
				totalCount.increment();
				if (maskerFunction.isMasked(simpleFastaSequenceWithId.sequence.charAt(pos-1))) {
					maskedCount.increment();
				}
			}
		});
		return maskedCount.doubleValue() / totalCount.doubleValue();
	}

	@SuppressWarnings("unused")
	private void validateProteinTranslation(Logger logger, Map<String, SimpleFastaSequenceWithIdAndExtra> loadedProteins, Map<String, SimpleFastaSequenceWithIdAndExtra> translatedProteins) {

		SetsCompareResult<String> compareResult = CollectionsHelper.compareTwoSets(loadedProteins.keySet(), translatedProteins.keySet());
		if (compareResult.uniqueToA.size()>0) {
			LoggerHelper.log(logger,Level.WARNING,"Found %,d protein ids missing in translated from gff file",compareResult.uniqueToA.size());
			compareResult.uniqueToA.stream().sorted().forEach(id->{
				SimpleFastaSequenceWithIdAndExtra loaded = loadedProteins.get(id);
				LoggerHelper.log(logger,Level.WARNING,"Loaded id:'%s'",id);
				LoggerHelper.log(logger,Level.WARNING,"Loaded:'%s'",loaded.sequence);
			});
		} else {
			LoggerHelper.log(logger,Level.INFO,"No protein ids missing in translated from gff file");
		}
		if (compareResult.uniqueToB.size()>0) {
			LoggerHelper.log(logger,Level.WARNING,"Found %,d protein ids missing in loaded fasta file",compareResult.uniqueToB.size());
			compareResult.uniqueToB.stream().sorted().forEach(id->{
				SimpleFastaSequenceWithIdAndExtra translated = translatedProteins.get(id);
				LoggerHelper.log(logger,Level.WARNING,"Translated id:'%s'",id);
				LoggerHelper.log(logger,Level.WARNING,"Translated:'%s'",translated.sequence);
			});
		} else {
			LoggerHelper.log(logger,Level.INFO,"No protein ids missing in loaded fasta file");
		}
		if (compareResult.common.size()>0) {
			LoggerHelper.log(logger,Level.INFO,"Found %,d matched protein ids between loaded from fasta and translated from gff file",compareResult.common.size());
			compareResult.common.stream().sorted().forEach(id->{
				SimpleFastaSequenceWithIdAndExtra loaded = loadedProteins.get(id);
				SimpleFastaSequenceWithIdAndExtra translated = translatedProteins.get(id);
				if (!loaded.sequence.equals(translated.sequence)) {
					LoggerHelper.log(logger,Level.WARNING,"Loaded protein sequence do not match translated from GFF data for protein id:'%s' gff id:'%s'",id,translated.extra);
					LoggerHelper.log(logger,Level.WARNING,"    Loaded:'%s'",loaded.sequence);
					LoggerHelper.log(logger,Level.WARNING,"Translated:'%s'",translated.sequence);
				}
			});
		} else {
			LoggerHelper.log(logger,Level.WARNING,"No matched protein ids between loaded from fasta and translated from gff file");
		}
	}

	private Map<String, Set<PfamDomain>> loadOrComputePfamDomains(Logger logger, Path inputDomains, Pattern domainsProteinMapper, boolean verbose, Map<String, SimpleFastaSequenceWithIdAndExtra> proteins, Path workingDir, String interproCommand, int fastaWidth) throws IOException, InterruptedException {
		Map<String, Set<PfamDomain>> ret=null;
		final MutableInt totalSkippedLines = new MutableInt();
		final MutableInt totalAddedDomains = new MutableInt();
		if (inputDomains!=null) {
			LoggerHelper.log(logger, Level.INFO, "Loading domains from input file:'%s'",inputDomains);
			ret = loadDomains(logger, inputDomains, domainsProteinMapper, totalAddedDomains, totalSkippedLines, verbose);
		} else if (!TextHelper.isNullOrEmpty(interproCommand)) {
			
			// ./interproscan-5.78-109.0/interproscan.sh --applications Pfam --input /scratch/abaqs/transposable-elements/Clamy1_translated-proteins.fasta --formats TSV --outfile Clamy1_pfam.tsv
			List<String> command = new ArrayList<>();
			Path interproWorkingDir = workingDir.resolve("interpro");
			String translatedInterproCommand = substituteWorkingDir(interproCommand, interproWorkingDir.toString());
			TextHelper.splitAndParceToCollection(command, translatedInterproCommand, PatternHelper.SPACE_LINE, s->s);
			CollectionsHelper.addAll(command, "--applications", "Pfam", "--formats", "TSV", "--tempdir",interproWorkingDir.toString());
			FilesHelper.createFolder(interproWorkingDir);
			Path interproProteinFasta = interproWorkingDir.resolve("interpro-proteins.fasta");
			dumpFasta(logger, proteins, interproProteinFasta, fastaWidth, StopCodonsRemove.all);
			Path interproDomainsOutput = interproWorkingDir.resolve("interpro-domains.tsv");
			CollectionsHelper.addAll(command, "--input", interproProteinFasta.toString(), "--outfile", interproDomainsOutput.toString());
			LoggerHelper.log(logger, Level.INFO, "Computing Interpro using command line '%s'", command.stream().collect(Collectors.joining(" ")));
			ProcessBuilder builder = new ProcessBuilder(command);
			Process run = builder
			.directory(workingDir.toFile())
			.redirectError(ProcessBuilder.Redirect.INHERIT)
			.redirectOutput(ProcessBuilder.Redirect.INHERIT)
			.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")))
			.start();
			int output = run.waitFor();
			if (output!=0) {
				throw ErrorExitException.ofMessage("Interpro analisys failed, rc=%d", output);
			}
			ret = loadDomains(logger, interproDomainsOutput, DEFAULT_DOMAINS_MAPPER, totalAddedDomains, totalSkippedLines, verbose);
			LoggerHelper.log(logger, Level.WARNING, "Done Interpro analisys");
		} else {
			LoggerHelper.log(logger, Level.WARNING, "No domains file or Interpro command line specified, assuming no domains");
			ret = new HashMap<>();
		}
		LoggerHelper.log(logger, Level.INFO, "Total added %,d domains to %,d unique proteins",totalAddedDomains.intValue(), ret.size());
		if (totalSkippedLines.intValue()>0) {
			LoggerHelper.log(logger, Level.WARNING, "Total skipped %,d lines in domains file",totalSkippedLines.intValue());
		}
		return ret;
	}

	private Map<String, Set<PfamDomain>> loadDomains(Logger logger, Path input, Pattern domainsProteinMapper, MutableInt totalAddedDomains, MutableInt totalSkippedLines, boolean verbose) throws IOException {
		Map<String, Set<PfamDomain>> ret = new HashMap<>();
		try (BufferedReader reader = FilesHelper.newBufferedReaderOptionallyGzipped(input)) {
			reader.lines().forEach(line->{
				Matcher m = domainsProteinMapper.matcher(line);
				if (m.matches()) {
					String proteinId = m.group("id");
					String pfam = m.group("domain").toLowerCase();
					ret.computeIfAbsent(proteinId, id->new HashSet<>()).add(PfamDomain.of(pfam));
					totalAddedDomains.increment();
					if (verbose) {
						LoggerHelper.log(logger, Level.INFO, "Added domain '%s' to protein '%s'",pfam,proteinId);
					}
				} else {
					totalSkippedLines.increment();
					if (verbose) {
						LoggerHelper.log(logger, Level.WARNING, "Skipped line in domains file:'%s'",line);
					}
				}
			});
		}
		return ret;
	}
	
	private Map<String, SimpleFastaSequenceWithIdAndExtra> translateProteinsFastaWithIdMapper(Logger logger, GFF3Data gffData, Gff3RecordIdMapper gff3ProteinIdMapper, Predicate<Gff3Record> geneCodingRecordsPredicate, GeneCode geneCode, boolean verbose) {
		LoggerHelper.log(logger, Level.INFO,"Translating proteins from gff3 data using gcode '%s(%d)'",geneCode.names[0],geneCode.id);
		Map<String, SimpleFastaSequenceWithIdAndExtra> ret = new HashMap<>();
		gffData.getRecordsByPredicate(geneCodingRecordsPredicate).forEach(rec->{
			try {
				SimpleFastaSequenceWithId scaffold = gffData.scaffolds.get(rec.seqid);
				if (scaffold!=null) {
					TranslationResult aminoacidSequence = rec.getTranslatedAminoacidSequence(scaffold.sequence,geneCode);
					String proteinId = gff3ProteinIdMapper.apply(rec);
					if (verbose && aminoacidSequence.hasOverhang()) {
						LoggerHelper.log(logger, Level.WARNING,"GFF record '%s' have overhang after translation:'%s'",rec.id,aminoacidSequence.overhang);
					}
					if (proteinId!=null) {
						if (!TextHelper.isNullOrEmpty(aminoacidSequence.output)) {
							ret.put(proteinId, new SimpleFastaSequenceWithIdAndExtra(proteinId, String.format("%s:%s", rec.parent.id,rec.id), aminoacidSequence.output, SequenceType.aminoacid));
						} else {
							LoggerHelper.log(logger, Level.WARNING, "Skipped mRNA '%s': empty aminoacid sequence",rec);
						}
					} else {
						LoggerHelper.log(logger, Level.WARNING, "Skipped mRNA '%s' protein id mapper return 'null'",rec);
					}
				} else {
					throw ExceptionsHelper.newRuntimeException("Scaffold sequence data not found for mRNA[%s], scaffold:'%s'", rec.id, rec.seqid);
				}
			} catch (RuntimeException e) {
				LoggerHelper.logException(logger, Level.INFO, e, "Error translating proteins for %s",rec.id);
				throw e;
			}
		});
		return ret;
	}

	private Map<String, SimpleFastaSequenceWithIdAndExtra> loadProteinsFastaWithIdMapper(Logger logger, Path inputProteinsFasta, FastaRecordIdMapper proteinFastaProteinIdMapper) throws IOException {
		LoggerHelper.log(logger, Level.INFO, "Loading proteins fasta from file:'%s'",inputProteinsFasta);
		Map<String, SimpleFastaSequenceWithIdAndExtra> ret = new HashMap<>();
		try (FastaFile in=new FastaFile(FilesHelper.newBufferedReaderOptionallyGzipped(inputProteinsFasta))) {
			while(in.hasMoreScaffolds()) {
				Scaffold s = in.getNextScaffold();
				SimpleFastaSequenceWithIdAndExtra protein = new SimpleFastaSequenceWithIdAndExtra(s.name, s.extra, s.getSequence(), SequenceType.aminoacid);
				String mappedId = proteinFastaProteinIdMapper.apply(protein);
				ret.put(mappedId, protein);
			}
		}
		LoggerHelper.log(logger, Level.INFO, "Loading proteins fasta completed, total %,d proteins loaded",ret.size());
		return ret;
	}

	private Map<String, SimpleFastaSequenceWithId> loadScaffoldsFasta(Logger logger, Path inputScaffoldsFasta) throws IOException {
		Map<String, SimpleFastaSequenceWithId> ret = new HashMap<>();
		LoggerHelper.log(logger, Level.INFO, "Loading scaffolds fasta from file:'%s'",inputScaffoldsFasta);
		try (FastaFile in=new FastaFile(FilesHelper.newBufferedReaderOptionallyGzipped(inputScaffoldsFasta))) {
			while(in.hasMoreScaffolds()) {
				Scaffold s = in.getNextScaffold();
				ret.put(s.name, new SimpleFastaSequenceWithId(s.name, s.getSequence(), SequenceType.nucleotide));
			}
		}
		LoggerHelper.log(logger, Level.INFO, "Loading scaffolds fasta completed, total %,d scaffolds loaded",ret.size());
		return ret;
	}

	private void dumpFasta(Logger logger, Map<String, SimpleFastaSequenceWithIdAndExtra> sequences, Path outputProteinsFasta, int fastaWidth, StopCodonsRemove removeStopCodons) throws IOException {
		try (PrintWriter wr=FilesHelper.newPrintWriterOrNull(outputProteinsFasta)) {
			sequences.values().stream().sorted((s1,s2)->TextHelper.compareStringAndNumbers(s1.id, s2.id)).forEach(sequence->{
				if (SequenceHelper.validateAminoacidSequence(sequence.sequence, SequenceValidateOption.hard).hasErrors()) {
					LoggerHelper.log(logger, Level.WARNING, "Potentially invalid protein sequence");
					LoggerHelper.log(logger, Level.WARNING, ">%s %s", sequence.id, sequence.extra);
					LoggerHelper.log(logger, Level.WARNING, "%s", sequence.sequence);
				}
				String seq = SequenceHelper.processStopCodons(sequence.sequence, removeStopCodons);
				if (!TextHelper.isNullOrEmpty(seq)) {
					wr.print(SequenceHelper.formatAsFastaWithId(sequence.id, sequence.extra, fastaWidth, seq, false, StopCodonsRemove.none));
				}
			});
		}
		
	}
	private static void showJava(Logger logger) {
		String runtimeName = System.getProperty("java.runtime.name","N/S");
		String runtimeVersion = System.getProperty("java.runtime.version","N/S");
		String vmName = System.getProperty("java.vm.name","N/S");
		String vmVersion = System.getProperty("java.version","N/S");
		String vmInfo = System.getProperty("java.vm.info","N/S");
		String javaVendor = System.getProperty("java.vendor","N/S");
		LoggerHelper.log(logger, Level.INFO,"Java Runtime: %s %s", runtimeName, runtimeVersion);
		LoggerHelper.log(logger, Level.INFO,"Java VM: %s %s %s", vmName, vmVersion, vmInfo);
		LoggerHelper.log(logger, Level.INFO,"Java Vendor: %s", javaVendor);
		long maxMemory = Runtime.getRuntime().maxMemory();
		if (Long.MAX_VALUE>=maxMemory) {
			LoggerHelper.log(logger, Level.INFO,"Java Memory: %,dM",maxMemory/(1024*1024));
		} else {
			LoggerHelper.log(logger, Level.INFO,"Java Memory: UNLIMITED");
		}
	}
}
